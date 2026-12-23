package com.esamkarm.sofra;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * سُفرة — تطبيق أندرويد يعرض واجهة سُفرة نفسها (WebView).
 * 1) يسأل الرابط الثابت (BuildConfig.BEACON + "/where") عن عنوان الخادم الحالي.
 * 2) إن كان الجهاز مسجّلاً: يفتح جلسة برمز الجهاز (POST /api/device/session) فلا يُطلب الدخول أبداً،
 *    حتى لو تغيّر الرابط المؤقت.
 * 3) أول مرة: يسجّل المستخدم الدخول، فتطلب الواجهة رمز جهاز وتحفظه عبر الجسر window.SofraApp.
 */
public class MainActivity extends Activity {
    private static final String PREFS = "sofra";
    private static final int ACCENT = Color.parseColor("#C4531D");

    private WebView web;
    private LinearLayout cover;
    private TextView coverMsg;
    private ProgressBar coverSpin;
    private Button coverRetry;
    private SharedPreferences prefs;
    private String baseUrl = "";
    private volatile boolean connecting = false;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int autoRetries = 0;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        getWindow().setStatusBarColor(ACCENT);

        FrameLayout root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(buildCover(), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " SofraApp/" + BuildConfig.VERSION_NAME);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "SofraApp");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (sameServer(u)) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                if (sameServer(Uri.parse(url))) { hideCover(); autoRetries = 0; }
            }
            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) serverLost();
            }
        });
        web.setDownloadListener((url, ua, cd, mime, len) -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
        });

        baseUrl = prefs.getString("last_url", "");
        connect();
    }

    // ------------------------------------------------------------ الاتصال
    private void connect() {
        if (connecting) return;
        connecting = true;
        showCover("جارٍ الاتصال بسُفرة…", false);
        new Thread(() -> {
            String url = null;
            try {
                JSONObject j = new JSONObject(httpGet(BuildConfig.BEACON + "/where"));
                url = j.optString("url", "").replaceAll("/+$", "");
            } catch (Exception ignored) { }
            if (url == null || url.isEmpty()) url = prefs.getString("last_url", "");
            if (url == null || url.isEmpty()) {
                connecting = false;
                ui.post(() -> showCover("تعذّر الوصول إلى سُفرة.\nتأكد من الإنترنت ثم حاول مجدداً.", true));
                return;
            }
            final String target = url;
            prefs.edit().putString("last_url", target).apply();

            String token = prefs.getString("device_token", "");
            if (token != null && !token.isEmpty()) {
                int code = openSession(target, token);
                if (code == 401) prefs.edit().remove("device_token").apply();   // ألغي الجهاز من الإدارة: نطلب الدخول من جديد
            }
            connecting = false;
            ui.post(() -> { baseUrl = target; web.loadUrl(target + "/"); });
        }).start();
    }

    /** يفتح جلسة برمز الجهاز وينقل الكوكي إلى الـ WebView. يعيد رمز HTTP (أو 0 عند خطأ شبكة). */
    private int openSession(String base, String token) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + "/api/device/session").openConnection();
            c.setConnectTimeout(15000); c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            JSONObject b = new JSONObject();
            b.put("token", token);
            b.put("app_version", BuildConfig.VERSION_NAME);
            try (OutputStream o = c.getOutputStream()) { o.write(b.toString().getBytes(StandardCharsets.UTF_8)); }
            int code = c.getResponseCode();
            if (code == 200) {
                Map<String, List<String>> h = c.getHeaderFields();
                CookieManager cm = CookieManager.getInstance();
                for (Map.Entry<String, List<String>> e : h.entrySet()) {
                    if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie"))
                        for (String v : e.getValue()) cm.setCookie(base, v);
                }
                cm.flush();
            }
            return code;
        } catch (Exception e) {
            return 0;
        } finally { if (c != null) c.disconnect(); }
    }

    private static String httpGet(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(12000); c.setReadTimeout(12000);
        c.setRequestProperty("Cache-Control", "no-cache");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    private boolean sameServer(Uri u) {
        if (u == null || u.getHost() == null || baseUrl.isEmpty()) return false;
        Uri b = Uri.parse(baseUrl);
        return u.getHost().equalsIgnoreCase(b.getHost());
    }

    /** الخادم لا يرد (أُعيد تشغيله وتغيّر الرابط، أو انقطع الإنترنت): نسأل الرابط الثابت من جديد تلقائياً */
    private void serverLost() {
        showCover("الخادم يُعاد تشغيله أو تغيّر الرابط…\nنعيد الاتصال تلقائياً.", true);
        if (autoRetries < 30) {
            autoRetries++;
            ui.postDelayed(this::connect, Math.min(30000, 4000L * autoRetries));
        }
    }

    // ------------------------------------------------------------ الجسر مع الواجهة (window.SofraApp)
    private class Bridge {
        @JavascriptInterface public boolean hasDevice() { String t = prefs.getString("device_token", ""); return t != null && !t.isEmpty(); }
        @JavascriptInterface public String deviceName() {
            String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
            String d = Build.MODEL == null ? "" : Build.MODEL;
            String n = d.toLowerCase().startsWith(m.toLowerCase()) ? d : (m + " " + d);
            return n.trim().isEmpty() ? "Android" : n.trim();
        }
        @JavascriptInterface public String appVersion() { return BuildConfig.VERSION_NAME; }
        @JavascriptInterface public void saveDevice(String token) { if (token != null && !token.isEmpty()) prefs.edit().putString("device_token", token).apply(); }
        @JavascriptInterface public void forget() {
            prefs.edit().remove("device_token").apply();
            ui.post(() -> { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush(); });
        }
        @JavascriptInterface public void reconnect() { ui.post(() -> { autoRetries = 0; connect(); }); }
    }

    // ------------------------------------------------------------ شاشة الانتظار / الخطأ
    private View buildCover() {
        cover = new LinearLayout(this);
        cover.setOrientation(LinearLayout.VERTICAL);
        cover.setGravity(Gravity.CENTER);
        cover.setBackgroundColor(Color.parseColor("#FAF7F2"));
        cover.setPadding(48, 48, 48, 48);
        cover.setClickable(true);

        TextView logo = new TextView(this);
        logo.setText("سُفرة");
        logo.setTextSize(40);
        logo.setTypeface(Typeface.DEFAULT_BOLD);
        logo.setTextColor(ACCENT);
        logo.setGravity(Gravity.CENTER);
        cover.addView(logo);

        coverSpin = new ProgressBar(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 40; lp.gravity = Gravity.CENTER;
        cover.addView(coverSpin, lp);

        coverMsg = new TextView(this);
        coverMsg.setTextSize(16);
        coverMsg.setTextColor(Color.parseColor("#7D6E60"));
        coverMsg.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = 32;
        cover.addView(coverMsg, mp);

        coverRetry = new Button(this);
        coverRetry.setText("إعادة المحاولة");
        coverRetry.setOnClickListener(v -> { autoRetries = 0; connect(); });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = 32; bp.gravity = Gravity.CENTER;
        cover.addView(coverRetry, bp);
        coverRetry.setVisibility(View.GONE);
        return cover;
    }
    private void showCover(String msg, boolean retry) {
        cover.setVisibility(View.VISIBLE);
        coverMsg.setText(msg);
        coverRetry.setVisibility(retry ? View.VISIBLE : View.GONE);
        coverSpin.setVisibility(retry ? View.GONE : View.VISIBLE);
    }
    private void hideCover() { cover.setVisibility(View.GONE); }

    // ------------------------------------------------------------ دورة الحياة
    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onPause() {
        if (web != null) web.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }
}
