package com.waterwakes.app;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import java.io.ByteArrayOutputStream;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {
    private static final String START_URL = "https://appassets.androidplatform.net/assets/index.html";
    private static final int PICK_PHOTO = 1001;
    private static final int TAKE_PHOTO = 1002;
    private WebView web;
    private AudioBridge audio;
    private CastBridge cast;
    private ValueCallback<Uri[]> fileCallback;
    private Uri cameraUri;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.addJavascriptInterface(new NativeBridge(), "WakesNative");
        audio = new AudioBridge(this, web);
        web.addJavascriptInterface(audio, "WakesAudio");
        if (getPackageName().endsWith(".twosc")) {   // the second screen exists only in the 2sc app
            cast = new CastBridge(this, web, this::saveImage);
            web.addJavascriptInterface(cast, "WakesCast");
        }
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }
        });

        // Photo picker: "Take a photo" opens the camera, "Choose from gallery" opens the picture picker.
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    if (params.isCaptureEnabled()) openCamera();
                    else {
                        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("image/*");
                        startActivityForResult(Intent.createChooser(i, "Choose a picture"), PICK_PHOTO);
                    }
                } catch (Exception e) {
                    fileCallback = null;
                    callback.onReceiveValue(null);
                    Toast.makeText(MainActivity.this, "Couldn't open the camera or gallery", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });

        setContentView(web);
        goImmersive();
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(START_URL);
    }

    /** Full screen: hide the status and navigation bars; a swipe from the edge shows them briefly. */
    private void goImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) goImmersive();
    }

    /** Lets the page save pictures into the phone's gallery (Pictures/Water Wakes), in chunks. */
    private class NativeBridge {
        private File temp;
        private String name, mime;

        @JavascriptInterface
        public boolean available() { return true; }

        @JavascriptInterface
        public void begin(String fileName, String mimeType) {
            name = fileName; mime = mimeType;
            temp = new File(getCacheDir(), "export.tmp");
            if (temp.exists()) temp.delete();
        }

        @JavascriptInterface
        public boolean append(String base64) {
            try (FileOutputStream out = new FileOutputStream(temp, true)) {
                out.write(Base64.decode(base64, Base64.DEFAULT));
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public String finish() {
            String where = saveImage(temp, name, mime);
            if (!where.isEmpty()) temp.delete();
            return where;
        }
    }

    /** Copies a picture into the gallery (Pictures/Water Wakes). Returns where it went, or "" if that failed. */
    private String saveImage(File file, String name, String mime) {
        try {
            String where;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Images.Media.MIME_TYPE, mime);
                v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Water Wakes");
                ContentResolver cr = getContentResolver();
                Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (uri == null) return "";
                try (OutputStream out = cr.openOutputStream(uri); InputStream in = new FileInputStream(file)) {
                    copy(in, out);
                }
                where = "Pictures/Water Wakes";
            } else {
                File dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
                if (dir == null) return "";
                dir.mkdirs();
                File dest = new File(dir, name);
                try (OutputStream out = new FileOutputStream(dest); InputStream in = new FileInputStream(file)) {
                    copy(in, out);
                }
                where = dest.getAbsolutePath();
            }
            final String msg = "Saved to " + where;
            runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
            return where;
        } catch (Exception e) {
            return "";
        }
    }

    private static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    /** On Android 10+ the camera writes the full photo into Pictures/Water Wakes; older phones get the camera's preview image. */
    private void openCamera() {
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        cameraUri = null;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "WaterWakes_photo_" + System.currentTimeMillis() + ".jpg");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Water Wakes");
            cameraUri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (cameraUri != null) {
                i.putExtra(MediaStore.EXTRA_OUTPUT, cameraUri);
                i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
        }
        startActivityForResult(i, TAKE_PHOTO);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if ((requestCode != PICK_PHOTO && requestCode != TAKE_PHOTO) || fileCallback == null) {
            super.onActivityResult(requestCode, resultCode, data);
            return;
        }
        Uri[] result = null;
        if (requestCode == PICK_PHOTO) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) result = new Uri[]{data.getData()};
        } else if (resultCode == RESULT_OK && cameraUri != null) {
            result = new Uri[]{cameraUri};
        } else {
            if (cameraUri != null) { try { getContentResolver().delete(cameraUri, null, null); } catch (Exception ignored) {} }
            if (resultCode == RESULT_OK && data != null && data.getExtras() != null) {
                Object bmp = data.getExtras().get("data");
                if (bmp instanceof Bitmap) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    ((Bitmap) bmp).compress(Bitmap.CompressFormat.JPEG, 92, bytes);
                    String b64 = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
                    web.evaluateJavascript("window.__loadPhotoData('data:image/jpeg;base64," + b64 + "')", null);
                }
            }
        }
        cameraUri = null;
        fileCallback.onReceiveValue(result);
        fileCallback = null;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == AudioBridge.PERMISSION_REQUEST && audio != null) {
            audio.onPermissionResult(results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (audio != null) audio.pause();
        if (web != null) { web.onPause(); web.pauseTimers(); }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (audio != null) audio.resume();
        if (web != null) { web.onResume(); web.resumeTimers(); }
        goImmersive();
    }

    @Override
    public void onBackPressed() {
        // Close the settings sheet if it is open; otherwise send the app to the background.
        web.evaluateJavascript("window.__back ? window.__back() : false", value -> {
            if (!"true".equals(value)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onDestroy() {
        if (audio != null) audio.stop();
        if (cast != null) cast.stop();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
