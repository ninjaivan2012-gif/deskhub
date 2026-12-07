package com.deskhub.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.DisplayCutout;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * DeskHub phone app: a full-screen, always-on window onto the panel served by
 * the PC (http://127.0.0.1:8765, tunnelled over USB by `adb reverse`), plus the
 * native bits a WebView can't do on its own: speech, haptics, screen brightness,
 * a low-power camera presence check, direct HTTP to the WLED light strip, and
 * the camera-cutout position (where the page wheel goes).
 */
public class MainActivity extends Activity {

    private static final String URL = "http://127.0.0.1:8765/?app=1";
    private static final int REQ_MIC = 1, REQ_CAM = 2;

    private WebView web;
    private SpeechRecognizer recognizer;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newFixedThreadPool(3);
    private boolean listenAfterPermission = false;

    private static final String OFFLINE_HTML =
        "<html><body style='background:#050506;color:#fff;font-family:sans-serif;"
        + "display:flex;align-items:center;justify-content:center;height:100%;margin:0;text-align:center'>"
        + "<div><h2 style='font-weight:600'>Waiting for your PC&hellip;</h2>"
        + "<p style='color:rgba(255,255,255,.5)'>Plug the phone into the PC with USB.<br>"
        + "DeskHub must be running on the PC. Retrying automatically.</p></div></body></html>";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#050506"));
        web.setHapticFeedbackEnabled(true);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.addJavascriptInterface(new Bridge(), "DeskHubNative");

        web.setWebViewClient(new WebViewClient() {
            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView view, int code, String desc, String failingUrl) {
                view.loadDataWithBaseURL(null, OFFLINE_HTML, "text/html", "utf-8", null);
                main.removeCallbacks(retry);
                main.postDelayed(retry, 3000);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                sendInsets();
            }
        });

        if (Build.VERSION.SDK_INT >= 28) {
            web.setOnApplyWindowInsetsListener((v, insets) -> {
                main.post(this::sendInsets);
                return v.onApplyWindowInsets(insets);
            });
        }

        setContentView(web);
        web.loadUrl(URL);
    }

    private final Runnable retry = () -> web.loadUrl(URL);

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        main.postDelayed(this::sendInsets, 300); // phone flipped: camera moved sides
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() { /* stay on the hub */ }

    @Override
    protected void onPause() {
        super.onPause();
        stopPresenceLoop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (presenceInterval > 0) startPresenceLoop();
    }

    @Override
    protected void onDestroy() {
        if (recognizer != null) recognizer.destroy();
        stopPresenceLoop();
        net.shutdownNow();
        super.onDestroy();
    }

    private void js(String code) {
        main.post(() -> web.evaluateJavascript(code, null));
    }

    private boolean has(String perm) {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    // ---------- camera cutout (where the page wheel lives) ----------

    private void sendInsets() {
        float d = getResources().getDisplayMetrics().density;
        int l = 0, r = 0, t = 0, b = 0;
        if (Build.VERSION.SDK_INT >= 28) {
            WindowInsets wi = web.getRootWindowInsets();
            DisplayCutout dc = wi == null ? null : wi.getDisplayCutout();
            if (dc != null) {
                l = dc.getSafeInsetLeft(); r = dc.getSafeInsetRight();
                t = dc.getSafeInsetTop(); b = dc.getSafeInsetBottom();
            }
        }
        js(String.format(java.util.Locale.US,
                "window.onInsets && onInsets({left:%.1f,right:%.1f,top:%.1f,bottom:%.1f})",
                l / d, r / d, t / d, b / d));
    }

    // ---------- speech ----------

    private void startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("window.onNativeSpeechError && onNativeSpeechError('no-recognizer')");
            return;
        }
        if (!has(Manifest.permission.RECORD_AUDIO)) {
            listenAfterPermission = true;
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new Listener());
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        recognizer.cancel();
        recognizer.startListening(i);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (req == REQ_MIC) {
            if (ok && listenAfterPermission) startListening();
            else if (!ok) js("window.onNativeSpeechError && onNativeSpeechError('not-allowed')");
            listenAfterPermission = false;
        } else if (req == REQ_CAM && ok && presenceInterval > 0) {
            startPresenceLoop();
        }
    }

    private class Listener implements RecognitionListener {
        @Override public void onReadyForSpeech(Bundle b) { js("window.onNativeSpeechState && onNativeSpeechState('listening')"); }
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float v) {}
        @Override public void onBufferReceived(byte[] b) {}
        @Override public void onEndOfSpeech() { js("window.onNativeSpeechState && onNativeSpeechState('thinking')"); }
        @Override public void onPartialResults(Bundle b) {}
        @Override public void onEvent(int t, Bundle b) {}

        @Override public void onError(int error) {
            String name;
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: name = "no-speech"; break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: name = "not-allowed"; break;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: name = "network"; break;
                default: name = "error-" + error;
            }
            js("window.onNativeSpeechError && onNativeSpeechError(" + JSONObject.quote(name) + ")");
        }

        @Override public void onResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            String text = (r == null || r.isEmpty()) ? "" : r.get(0);
            js("window.onNativeSpeech && onNativeSpeech(" + JSONObject.quote(text) + ")");
        }
    }

    // ---------- presence: one tiny camera snapshot every N seconds ----------
    // Opens the front camera briefly, grabs one low-res frame, compares a 16x12
    // brightness grid with the previous one, and closes the camera again.
    // Nothing is saved or sent anywhere: only a "movement score" goes to the page.

    private long presenceInterval = 0;
    private Camera cam;
    private float[] lastGrid;
    private boolean presenceRunning = false;

    private final Runnable presenceTick = new Runnable() {
        @Override public void run() {
            if (!presenceRunning) return;
            snapshot();
            main.postDelayed(this, presenceInterval);
        }
    };

    private void startPresenceLoop() {
        if (presenceInterval <= 0) return;
        if (!has(Manifest.permission.CAMERA)) {
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
            return;
        }
        if (presenceRunning) return;
        presenceRunning = true;
        main.postDelayed(presenceTick, 1500);
    }

    private void stopPresenceLoop() {
        presenceRunning = false;
        main.removeCallbacks(presenceTick);
        releaseCam();
    }

    private void releaseCam() {
        if (cam != null) {
            try { cam.setPreviewCallback(null); cam.stopPreview(); } catch (Exception ignored) {}
            try { cam.release(); } catch (Exception ignored) {}
            cam = null;
        }
    }

    @SuppressWarnings("deprecation")
    private void snapshot() {
        if (cam != null) return;
        try {
            int id = -1;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) { id = i; break; }
            }
            if (id < 0) return;
            cam = Camera.open(id);
            Camera.Parameters p = cam.getParameters();
            Camera.Size best = null;
            for (Camera.Size sz : p.getSupportedPreviewSizes())
                if (best == null || sz.width * sz.height < best.width * best.height) best = sz;
            if (best != null) p.setPreviewSize(best.width, best.height);
            cam.setParameters(p);
            final int w = p.getPreviewSize().width, h = p.getPreviewSize().height;
            cam.setPreviewTexture(new SurfaceTexture(10));
            cam.startPreview();
            // give auto-exposure a moment, then take one frame
            main.postDelayed(() -> {
                if (cam == null) return;
                try {
                    cam.setOneShotPreviewCallback((data, c) -> {
                        analyze(data, w, h);
                        releaseCam();
                    });
                } catch (Exception e) { releaseCam(); }
            }, 900);
            main.postDelayed(this::releaseCam, 3000); // safety net
        } catch (Exception e) {
            releaseCam();
        }
    }

    private void analyze(byte[] nv21, int w, int h) {
        if (nv21 == null || nv21.length < w * h) return;
        final int GW = 16, GH = 12;
        float[] g = new float[GW * GH];
        int[] n = new int[GW * GH];
        for (int y = 0; y < h; y += 2) {
            int gy = y * GH / h;
            for (int x = 0; x < w; x += 2) {
                int gx = x * GW / w;
                g[gy * GW + gx] += nv21[y * w + x] & 0xff;
                n[gy * GW + gx]++;
            }
        }
        float mean = 0;
        for (int i = 0; i < g.length; i++) { g[i] /= Math.max(1, n[i]); mean += g[i]; }
        mean /= g.length;
        for (int i = 0; i < g.length; i++) g[i] -= mean; // ignore overall exposure changes
        float score = 0;
        int changed = 0;
        if (lastGrid != null) {
            for (int i = 0; i < g.length; i++) {
                float d = Math.abs(g[i] - lastGrid[i]);
                score += d;
                if (d > 14) changed++;
            }
            score /= g.length;
        }
        boolean moved = lastGrid != null && (changed > g.length * 0.06f || score > 7);
        lastGrid = g;
        js(String.format(java.util.Locale.US,
                "window.onPresence && onPresence({moved:%b,score:%.1f,dark:%b})", moved, score, mean < 18));
    }

    // ---------- HTTP (for the WLED light strip on the home Wi-Fi) ----------

    private void httpRequest(final String id, final String method, final String url, final String body) {
        net.execute(() -> {
            int status = 0;
            String text = "";
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(3000);
                c.setReadTimeout(6000);
                c.setRequestMethod(method);
                if (body != null && !body.isEmpty()) {
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json");
                    try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes("UTF-8")); }
                }
                status = c.getResponseCode();
                InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                if (in != null) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int k;
                    while ((k = in.read(buf)) > 0) bo.write(buf, 0, k);
                    text = bo.toString("UTF-8");
                }
            } catch (Exception e) {
                status = 0;
                text = String.valueOf(e.getMessage());
            } finally {
                if (c != null) c.disconnect();
            }
            js("window.__nativeHttp && __nativeHttp(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(text) + ")");
        });
    }

    // ---------- JS bridge (window.DeskHubNative) ----------

    private class Bridge {
        @JavascriptInterface
        public void listen() { main.post(MainActivity.this::startListening); }

        @JavascriptInterface
        public void stopListening() { main.post(() -> { if (recognizer != null) recognizer.cancel(); }); }

        @JavascriptInterface
        @SuppressWarnings("deprecation")
        public void vibrate(long ms) {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.vibrate(ms);
        }

        /** kind: "tap" (button), "tick" (wheel detent), "confirm" (hold done / page change) */
        @JavascriptInterface
        @SuppressWarnings("deprecation")
        public void haptic(String kind) {
            main.post(() -> {
                int c;
                switch (kind == null ? "" : kind) {
                    case "tick": c = HapticFeedbackConstants.CLOCK_TICK; break;
                    case "confirm": c = HapticFeedbackConstants.LONG_PRESS; break;
                    default: c = HapticFeedbackConstants.VIRTUAL_KEY;
                }
                web.performHapticFeedback(c, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
                        | HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
            });
        }

        /** 0..1 sets this screen's brightness; anything else returns to the system setting */
        @JavascriptInterface
        public void setBrightness(float v) {
            main.post(() -> {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = (v >= 0 && v <= 1) ? Math.max(0.01f, v) : -1f;
                getWindow().setAttributes(lp);
            });
        }

        /** Start (intervalMs > 0) or stop (0) the camera presence check. */
        @JavascriptInterface
        public void presence(long intervalMs) {
            main.post(() -> {
                presenceInterval = intervalMs;
                if (intervalMs > 0) startPresenceLoop(); else stopPresenceLoop();
            });
        }

        @JavascriptInterface
        public void http(String id, String method, String url, String body) {
            if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return;
            httpRequest(id, method == null ? "GET" : method, url, body);
        }

        @JavascriptInterface
        public void requestInsets() { main.post(MainActivity.this::sendInsets); }

        @JavascriptInterface
        public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception e) { return "?"; }
        }
    }
}
