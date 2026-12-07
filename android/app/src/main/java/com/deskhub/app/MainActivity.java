package com.deskhub.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.util.ArrayList;

/**
 * DeskHub phone app: a full-screen, always-on window onto the panel served by
 * the PC (http://127.0.0.1:8765, tunnelled over USB by `adb reverse`), plus
 * native speech recognition, which a plain WebView doesn't offer.
 */
public class MainActivity extends Activity {

    private static final String URL = "http://127.0.0.1:8765/?app=1";
    private static final int REQ_MIC = 1;

    private WebView web;
    private SpeechRecognizer recognizer;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean listenAfterPermission = false;

    private static final String OFFLINE_HTML =
        "<html><body style='background:#0b0d10;color:#e8ecf1;font-family:sans-serif;"
        + "display:flex;align-items:center;justify-content:center;height:100%;margin:0;text-align:center'>"
        + "<div><div style='font-size:56px'>&#128268;</div>"
        + "<h2>Waiting for your PC&hellip;</h2>"
        + "<p style='color:#8b95a3'>Plug the phone into the PC with USB.<br>"
        + "DeskHub must be running on the PC.<br>Retrying automatically.</p></div></body></html>";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0b0d10"));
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
                // Only fires for the main page: PC not reachable yet.
                view.loadDataWithBaseURL(null, OFFLINE_HTML, "text/html", "utf-8", null);
                main.removeCallbacks(retry);
                main.postDelayed(retry, 3000);
            }
        });

        setContentView(web);
        web.loadUrl(URL);
    }

    private final Runnable retry = () -> web.loadUrl(URL);

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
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
    public void onBackPressed() {
        // Stay on the hub; the Home button still leaves the app.
    }

    @Override
    protected void onDestroy() {
        if (recognizer != null) recognizer.destroy();
        super.onDestroy();
    }

    // ---------- speech ----------

    private void js(String code) {
        main.post(() -> web.evaluateJavascript(code, null));
    }

    private boolean hasMic() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("window.onNativeSpeechError && onNativeSpeechError('no-recognizer')");
            return;
        }
        if (!hasMic()) {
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
        if (req == REQ_MIC) {
            boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            if (ok && listenAfterPermission) startListening();
            else if (!ok) js("window.onNativeSpeechError && onNativeSpeechError('not-allowed')");
            listenAfterPermission = false;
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

        @JavascriptInterface
        public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception e) { return "?"; }
        }
    }
}
