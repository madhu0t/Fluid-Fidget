package com.waterwakes.app;

import android.app.Activity;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.UUID;

/** Connects the page (window.WakesCast) to {@link CastServer}, which shows the fluid on a tablet's browser. */
class CastBridge implements CastServer.Host {
    interface Saver { void save(File file, String name, String mime); }

    private final Activity activity;
    private final WebView web;
    private final Saver saver;
    private final CastServer server = new CastServer(this);

    CastBridge(Activity activity, WebView web, Saver saver) { this.activity = activity; this.web = web; this.saver = saver; }

    @JavascriptInterface
    public String start() {
        try { if (address() != null) server.start(); } catch (IOException ignored) { }
        return status();
    }

    @JavascriptInterface
    public void stop() { server.stop(); }

    /** Empty when off or when there is no Wi-Fi, otherwise the address to open on the tablet. */
    @JavascriptInterface
    public String status() {
        String ip = address();
        return server.running() && ip != null ? "http://" + ip + ":" + server.port() + "/" : "";
    }

    @JavascriptInterface
    public boolean running() { return server.running(); }

    @JavascriptInterface
    public String clients() { return server.clientIds(); }

    @JavascriptInterface
    public void send(String json) { server.send(json); }

    @JavascriptInterface
    public void sendTo(int id, String json) { server.sendTo(id, json); }

    /** Allows the tablet to post one picture back; returns the one-time key it must use. */
    @JavascriptInterface
    public String expectPicture(String name) {
        String key = UUID.randomUUID().toString();
        server.expectPicture(key, name);
        return key;
    }

    @Override public InputStream asset(String name) throws IOException { return activity.getAssets().open(name); }
    @Override public void onClients(String ids) { js("window.__castClients && window.__castClients(" + ids + ")"); }
    @Override public void onMessage(int id, String text) { js("window.__castMessage && window.__castMessage(" + id + "," + JSONObject.quote(text) + ")"); }

    @Override
    public void onPicture(InputStream body, String name) throws IOException {
        File f = File.createTempFile("cast", ".png", activity.getCacheDir());
        try {
            try (OutputStream out = new FileOutputStream(f)) {
                byte[] b = new byte[1 << 16];
                for (int n; (n = body.read(b)) > 0; ) out.write(b, 0, n);
            }
            saver.save(f, name, "image/png");
        } finally { f.delete(); }
    }

    private void js(String code) {
        activity.runOnUiThread(() -> { if (!activity.isDestroyed()) web.evaluateJavascript(code, null); });
    }

    /** This phone's address on the Wi-Fi, or on its own hotspot. Mobile data and VPN addresses are skipped. */
    private static String address() {
        String best = null; int bestScore = 0;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint()) continue;
                String name = n.getName();
                int score = name.startsWith("wlan") || name.startsWith("swlan") ? 3
                        : name.startsWith("ap") || name.startsWith("softap") || name.startsWith("eth") ? 2
                        : name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun") || name.startsWith("dummy") ? 0 : 1;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress() && score > bestScore) { best = a.getHostAddress(); bestScore = score; }
                }
            }
        } catch (Exception ignored) { }
        return best;
    }
}
