package com.waterwakes.app;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A tiny web server for the "second screen": it hands the fluid page to a tablet's browser over Wi-Fi and streams
 * finger movements and settings to it through a WebSocket. Plain Java (no Android classes), so it can be tested on a PC.
 */
class CastServer {
    interface Host {
        InputStream asset(String name) throws IOException;
        void onClients(String ids);              // for example "[1,4]"
        void onMessage(int id, String text);
        void onPicture(InputStream body, String name) throws IOException;
    }

    static final int FIRST_PORT = 8787;
    private static final int MAX_CLIENTS = 20, MAX_QUEUE = 1500, MAX_CLIENT_FRAME = 4096;
    private static final long MAX_PICTURE = 60L * 1024 * 1024;
    private static final byte[] KEEPALIVE = "{\"t\":\"k\"}".getBytes(StandardCharsets.UTF_8);

    private final Host host;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket server;
    private String pictureKey, pictureName;   // one picture may be posted back per request from the phone
    private long pictureUntil;

    CastServer(Host host) { this.host = host; }

    boolean running() { ServerSocket s = server; return s != null && !s.isClosed(); }
    int port() { ServerSocket s = server; return s == null ? 0 : s.getLocalPort(); }
    String clientIds() {
        java.util.TreeSet<Integer> ids = new java.util.TreeSet<>();
        for (Client c : clients) ids.add(c.id);
        return ids.toString().replace(" ", "");
    }

    synchronized void start() throws IOException {
        if (running()) return;
        IOException last = null;
        for (int p = FIRST_PORT; p < FIRST_PORT + 10; p++) {
            ServerSocket s = new ServerSocket();
            try {
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(p));
                server = s;
                thread("cast-accept", () -> acceptLoop(s));
                return;
            } catch (IOException e) { last = e; close(s); }
        }
        throw last;
    }

    synchronized void stop() {
        ServerSocket s = server; server = null;
        if (s != null) close(s);
        for (Client c : clients) c.close();
    }

    /** Never blocks: every screen has its own queue and writer thread. */
    void send(String text) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        for (Client c : clients) c.offer(b);
    }

    void sendTo(int id, String text) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        for (Client c : clients) if (c.id == id) c.offer(b);
    }

    synchronized void expectPicture(String key, String name) {
        pictureKey = key; pictureName = name; pictureUntil = System.currentTimeMillis() + 20000;
    }
    private synchronized String takePicture(String key) {
        if (pictureKey == null || !pictureKey.equals(key) || System.currentTimeMillis() > pictureUntil) return null;
        pictureKey = null; return pictureName;
    }

    private void acceptLoop(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                Socket k = s.accept();
                thread("cast-client", () -> { try { serve(k); } catch (Exception ignored) { } finally { close(k); } });
            } catch (IOException e) {
                if (!s.isClosed()) try { Thread.sleep(50); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private void serve(Socket k) throws Exception {
        k.setTcpNoDelay(true); k.setSoTimeout(10000);
        InputStream in = new BufferedInputStream(k.getInputStream());
        OutputStream out = new BufferedOutputStream(k.getOutputStream(), 1 << 16);
        String[] req = line(in).split(" ");
        if (req.length < 2) return;
        Map<String, String> h = new HashMap<>();
        for (String l; !(l = line(in)).isEmpty(); ) {
            int c = l.indexOf(':');
            if (c > 0) h.put(l.substring(0, c).trim().toLowerCase(Locale.ROOT), l.substring(c + 1).trim());
            if (h.size() > 60) return;
        }
        int q = req[1].indexOf('?');
        String path = q < 0 ? req[1] : req[1].substring(0, q), query = q < 0 ? "" : req[1].substring(q + 1);
        // Pages from other sites must not be able to talk to this server through a browser on the same Wi-Fi.
        String origin = h.get("origin");
        if (origin != null && !origin.equals("http://" + h.get("host"))) { reply(out, "403 Forbidden", "text/plain", new byte[0]); return; }

        if (path.equals("/ws") && h.get("sec-websocket-key") != null) { webSocket(k, in, out, h.get("sec-websocket-key")); return; }
        if (req[0].equals("POST") && path.equals("/snap")) {
            String name = query.startsWith("k=") ? takePicture(query.substring(2)) : null;
            long len = h.get("content-length") == null ? -1 : Long.parseLong(h.get("content-length"));
            if (name == null || len <= 0 || len > MAX_PICTURE) { reply(out, "403 Forbidden", "text/plain", new byte[0]); return; }
            host.onPicture(new Limited(in, len), name);
            reply(out, "200 OK", "text/plain", "ok".getBytes(StandardCharsets.UTF_8)); return;
        }
        if (!req[0].equals("GET")) { reply(out, "405 Method Not Allowed", "text/plain", new byte[0]); return; }
        switch (path) {
            case "/": case "/index.html":
                String page = new String(readAll(host.asset("index.html")), StandardCharsets.UTF_8)
                        .replaceFirst("<head>", "<head><script>window.WW_DISPLAY=true</script>");
                reply(out, "200 OK", "text/html; charset=utf-8", page.getBytes(StandardCharsets.UTF_8)); return;
            case "/d3-delaunay.min.js": case "/qrcode.min.js":
                reply(out, "200 OK", "text/javascript; charset=utf-8", readAll(host.asset(path.substring(1)))); return;
            default:
                reply(out, "404 Not Found", "text/plain", new byte[0]);
        }
    }

    private static void reply(OutputStream out, String status, String type, byte[] body) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(body); out.flush();
    }

    /* ---------------- WebSocket ---------------- */
    private void webSocket(Socket k, InputStream in, OutputStream out, String key) throws Exception {
        if (clients.size() >= MAX_CLIENTS) { reply(out, "503 Service Unavailable", "text/plain", new byte[0]); return; }
        byte[] sha = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.UTF_8));
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                + Base64.getEncoder().encodeToString(sha) + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        k.setSoTimeout(15000);               // browsers answer our pings, so silence means the screen is gone
        Client c = new Client(k, out);
        clients.add(c);
        if (!running()) { clients.remove(c); return; }
        thread("cast-writer", c::writeLoop);
        host.onClients(clientIds());
        try { c.readLoop(in); }
        finally { clients.remove(c); c.close(); host.onClients(clientIds()); }
    }

    private final java.util.concurrent.atomic.AtomicInteger nextId = new java.util.concurrent.atomic.AtomicInteger();

    private class Client {
        final int id = nextId.incrementAndGet();
        final Socket socket; final OutputStream out;
        final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        volatile boolean open = true;
        Client(Socket s, OutputStream o) { socket = s; out = o; }

        void offer(byte[] b) { if (queue.size() > MAX_QUEUE) close(); else queue.add(b); }
        void close() { open = false; CastServer.close(socket); }

        void writeLoop() {
            try {
                long lastPing = 0;
                while (open) {
                    byte[] b = queue.poll(2, TimeUnit.SECONDS);
                    long now = System.currentTimeMillis();
                    if (now - lastPing > 4000) { frame(9, new byte[0]); lastPing = now; }
                    frame(1, b == null ? KEEPALIVE : b);
                    if (queue.isEmpty()) out.flush();
                }
            } catch (Exception e) { close(); }
        }

        private void frame(int op, byte[] b) throws IOException {
            out.write(0x80 | op);
            if (b.length < 126) out.write(b.length);
            else if (b.length < 65536) { out.write(126); out.write(b.length >> 8); out.write(b.length); }
            else { out.write(127); for (int i = 7; i >= 0; i--) out.write((int) ((long) b.length >> (8 * i))); }
            out.write(b);
        }

        void readLoop(InputStream in) throws IOException {
            while (open) {
                int op = need(in) & 15, l = need(in);
                boolean masked = (l & 128) != 0;
                int len = l & 127;
                if (len == 126) len = need(in) << 8 | need(in);
                if (len == 127 || len > MAX_CLIENT_FRAME || !masked) return;   // screens only ever send short notes
                byte[] mask = readFully(in, 4), data = readFully(in, len);
                for (int i = 0; i < len; i++) data[i] ^= mask[i & 3];
                if (op == 8) return;
                if (op == 1) host.onMessage(id, new String(data, StandardCharsets.UTF_8));
            }
        }
    }

    /* ---------------- Small helpers ---------------- */
    private static void thread(String name, Runnable r) { Thread t = new Thread(r, name); t.setDaemon(true); t.start(); }
    private static void close(java.io.Closeable c) { try { c.close(); } catch (IOException ignored) { } }
    private static int need(InputStream in) throws IOException { int b = in.read(); if (b < 0) throw new EOFException(); return b; }
    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        for (int o = 0; o < n; ) { int r = in.read(b, o, n - o); if (r < 0) throw new EOFException(); o += r; }
        return b;
    }
    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[1 << 14];
            for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }
    private static String line(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        for (int c; (c = need(in)) != '\n'; ) { if (c != '\r') s.append((char) c); if (s.length() > 8192) throw new IOException("line too long"); }
        return s.toString();
    }
    /** Ends after a fixed number of bytes; a dropped connection is an error, so half a picture is never saved. */
    private static class Limited extends InputStream {
        final InputStream in; long left;
        Limited(InputStream in, long n) { this.in = in; left = n; }
        @Override public int read() throws IOException { if (left <= 0) return -1; int b = need(in); left--; return b; }
        @Override public int read(byte[] b, int o, int n) throws IOException {
            if (left <= 0) return -1;
            int r = in.read(b, o, (int) Math.min(n, left));
            if (r < 0) throw new EOFException();
            left -= r; return r;
        }
    }
}
