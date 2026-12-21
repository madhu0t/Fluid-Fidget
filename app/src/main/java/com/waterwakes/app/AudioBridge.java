package com.waterwakes.app;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.Visualizer;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import java.util.Locale;

/**
 * Listens to music and reports loudness in five bands to the page:
 * bass, low-mid, mid, high and overall volume.
 *
 * Two sources:
 *  - "playback": what the phone is playing (Android's Visualizer on the output mix).
 *  - "mic": the microphone, for phones or music apps that block the playback route.
 * Both need the microphone permission (Android requires it for the Visualizer too).
 */
public class AudioBridge {
    public static final int PERMISSION_REQUEST = 2001;
    private static final float[] EDGES = {20f, 150f, 500f, 2000f, 8000f};

    private final Activity activity;
    private final WebView web;
    private Visualizer visualizer;
    private AudioRecord recorder;
    private Thread micThread;
    private volatile boolean micRunning;
    private volatile String wanted = null;     // source the page asked for, null = off
    private volatile boolean suspended = false;
    private final float[] bands = new float[5];
    private volatile long lastUpdate = 0;

    public AudioBridge(Activity activity, WebView web) {
        this.activity = activity;
        this.web = web;
    }

    // ---------------- Called from the page ----------------

    @JavascriptInterface
    public String start(String source) {
        wanted = "mic".equals(source) ? "mic" : "playback";
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.runOnUiThread(() -> activity.requestPermissions(
                    new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST));
            return "asking";
        }
        return begin();
    }

    @JavascriptInterface
    public void stop() {
        wanted = null;
        release();
    }

    /** "bass,lowmid,mid,high,volume,ageMs" */
    @JavascriptInterface
    public String bands() {
        synchronized (bands) {
            long age = lastUpdate == 0 ? 99999 : System.currentTimeMillis() - lastUpdate;
            return String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f,%.5f,%d",
                    bands[0], bands[1], bands[2], bands[3], bands[4], age);
        }
    }

    // ---------------- Lifecycle from MainActivity ----------------

    public void onPermissionResult(boolean granted) {
        if (wanted == null) return;
        if (!granted) { notifyPage("denied"); wanted = null; return; }
        notifyPage(begin());
    }

    public void pause() { suspended = true; release(); }

    public void resume() {
        suspended = false;
        if (wanted != null && activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin();
    }

    // ---------------- Internals ----------------

    private synchronized String begin() {
        release();
        if (suspended || wanted == null) return "idle";
        try {
            if ("mic".equals(wanted)) startMic(); else startVisualizer();
            return "running";
        } catch (Throwable t) {
            release();
            return "error:" + t.getClass().getSimpleName();
        }
    }

    private void startVisualizer() {
        visualizer = new Visualizer(0); // 0 = everything the phone is playing
        visualizer.setEnabled(false);
        int[] range = Visualizer.getCaptureSizeRange();
        visualizer.setCaptureSize(Math.min(1024, range[1]));
        visualizer.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);
        final int captureSize = visualizer.getCaptureSize();
        final float sampleRate = visualizer.getSamplingRate() / 1000f; // given in milli-hertz
        visualizer.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
            @Override public void onWaveFormDataCapture(Visualizer v, byte[] waveform, int rate) { }
            @Override public void onFftDataCapture(Visualizer v, byte[] fft, int rate) {
                int n = fft.length / 2;
                float[] mags = new float[n];
                for (int k = 1; k < n; k++) {
                    float re = fft[2 * k], im = fft[2 * k + 1];
                    mags[k] = (float) Math.sqrt(re * re + im * im) / 128f;
                }
                publish(mags, sampleRate / captureSize);
            }
        }, Visualizer.getMaxCaptureRate(), false, true);
        visualizer.setEnabled(true);
    }

    private void startMic() {
        final int rate = 44100, n = 1024;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, n * 4));
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("mic");
        recorder.startRecording();
        micRunning = true;
        micThread = new Thread(() -> {
            short[] buf = new short[n];
            float[] re = new float[n], im = new float[n], win = new float[n], mags = new float[n / 2];
            for (int i = 0; i < n; i++) win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)));
            while (micRunning) {
                int got = 0;
                while (got < n && micRunning) {
                    int r = recorder.read(buf, got, n - got);
                    if (r <= 0) break;
                    got += r;
                }
                if (got < n) continue;
                for (int i = 0; i < n; i++) { re[i] = buf[i] / 32768f * win[i]; im[i] = 0; }
                fft(re, im);
                for (int k = 1; k < n / 2; k++) mags[k] = (float) Math.sqrt(re[k] * re[k] + im[k] * im[k]) / 16f;
                publish(mags, (float) rate / n);
            }
        }, "WakesMic");
        micThread.start();
    }

    /** Average magnitude per band. */
    private void publish(float[] mags, float hzPerBin) {
        float[] out = new float[5];
        float total = 0; int totalN = 0;
        for (int b = 0; b < 4; b++) {
            int k0 = Math.max(1, (int) (EDGES[b] / hzPerBin)), k1 = Math.min(mags.length - 1, (int) (EDGES[b + 1] / hzPerBin));
            float sum = 0; int cnt = 0;
            for (int k = k0; k <= k1; k++) { sum += mags[k]; cnt++; }
            out[b] = cnt > 0 ? sum / cnt : 0;
            total += sum; totalN += cnt;
        }
        out[4] = totalN > 0 ? total / totalN : 0;
        synchronized (bands) {
            System.arraycopy(out, 0, bands, 0, 5);
            lastUpdate = System.currentTimeMillis();
        }
    }

    private synchronized void release() {
        if (visualizer != null) {
            try { visualizer.setEnabled(false); } catch (Throwable ignored) { }
            try { visualizer.release(); } catch (Throwable ignored) { }
            visualizer = null;
        }
        micRunning = false;
        if (micThread != null) { try { micThread.join(300); } catch (InterruptedException ignored) { } micThread = null; }
        if (recorder != null) {
            try { recorder.stop(); } catch (Throwable ignored) { }
            try { recorder.release(); } catch (Throwable ignored) { }
            recorder = null;
        }
        synchronized (bands) { for (int i = 0; i < 5; i++) bands[i] = 0; lastUpdate = 0; }
    }

    private void notifyPage(String state) {
        activity.runOnUiThread(() -> web.evaluateJavascript(
                "window.__audioState && window.__audioState('" + state + "')", null));
    }

    /** In-place radix-2 FFT. */
    private static void fft(float[] re, float[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) { float t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            float wr = (float) Math.cos(ang), wi = (float) Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                float cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k, b = i + k + len / 2;
                    float xr = re[b] * cr - im[b] * ci, xi = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                    float t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t;
                }
            }
        }
    }
}
