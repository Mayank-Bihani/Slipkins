package com.neurodicted.slipkins;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.DisplayCutout;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.google.firebase.analytics.FirebaseAnalytics;
import com.google.firebase.crashlytics.FirebaseCrashlytics;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Slipkins runs as a local web page inside a WebView.
 *
 * The page is served from the app's assets at https://appassets.androidplatform.net/,
 * a host reserved for this purpose that never reaches the network. A stable https
 * origin keeps localStorage (stars, opened worlds, the chosen hat and the mute setting)
 * between launches.
 *
 * Since v3.14 the page also talks to the app through window.SlipkinsNative (see Bridge below):
 * game events go to Firebase Analytics, page errors to Crashlytics, and the player can turn on a daily
 * Daily Glide reminder. Since v3.18 the bridge also shows real ads ({@link Ads}: MAX, LevelPlay, Google Ad Manager),
 * sells the seven Play products ({@link Billing}) and asks for privacy consent ({@link Consent}).
 */
public class MainActivity extends Activity {

    private static final String HOST = "appassets.androidplatform.net";
    private static final String START_URL = "https://" + HOST + "/index.html";
    private static final String ASSET_ROOT = "www";

    /** Back button: game -> level select -> title -> leave the app; hats go back to where they were opened from. */
    private static final String BACK_JS =
            "(function(){"
            // The game's own back step: closes a panel, leaves a level for the map, or goes home.
            + "if(window.slipkins&&window.slipkins.back){return !!window.slipkins.back();}"
            + "function vis(id){var e=document.getElementById(id);return e&&!e.hidden;}"
            + "if(vis('game')){document.getElementById('gMenu').click();return true;}"
            + "if(vis('wardrobe')){document.getElementById('wBack').click();return true;}"
            + "if(vis('select')){document.getElementById('selBack').click();return true;}"
            + "return false;})()";

    private WebView web;
    private FrameLayout root;
    private int nightMode;
    private int jsErrors;
    private static final int REQ_NOTIFY = 7;
    private Ads ads;
    private Updates updates;
    private Billing billing;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        // The emulator check starts the app with ci=true: keep its test runs out of the real Firebase numbers.
        if (BuildConfig.DEBUG && getIntent() != null && getIntent().getBooleanExtra("ci", false)) {
            FirebaseAnalytics.getInstance(this).setAnalyticsCollectionEnabled(false);
            FirebaseCrashlytics.getInstance().setCrashlyticsCollectionEnabled(false);
            Log.d(Events.TAG, "ci run: Firebase collection off, events still logged here");
        }
        noteReminderOpen(getIntent());

        root = new FrameLayout(this);
        root.setBackgroundColor(getColor(R.color.bg));

        // Debug builds only: lets the emulator check (scripts/emulator-check.js) read the page over DevTools.
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.bg));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setHapticFeedbackEnabled(false);
        web.setLongClickable(false);
        web.setOnLongClickListener(v -> true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100); // the layout is sized for the board; ignore system font scaling
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);

        web.setWebViewClient(new AssetClient());
        web.addJavascriptInterface(new Bridge(), "SlipkinsNative");

        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        applySystemBars();
        keepContentClearOfBars();

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl(START_URL);
        }
        startMoney();
    }

    /** Ads and purchases (v3.18). Ads wait for the consent answer; purchases do not need it. */
    private void startMoney() {
        ads = new Ads(new Ads.Host() {
            @Override public Activity activity() { return MainActivity.this; }
            @Override public void js(String code) { MainActivity.this.js(code); }
            @Override public FrameLayout overlay() { return root; }
            @Override public View web() { return web; }
        });
        billing = new Billing(new Billing.Host() {
            @Override public Activity activity() { return MainActivity.this; }
            @Override public void js(String code) { MainActivity.this.js(code); }
            @Override public void purchased(String id, boolean isNew) {
                runOnUiThread(() -> {
                    if (ads == null) return;
                    if (Billing.NOADS.equals(id)) ads.setNoAds(true);
                    if (isNew) ads.purchaseMade();
                });
            }
        });
        updates = new Updates(this);
        Rc.whenReady(() -> {
            if (isFinishing() || ads == null) return;
            js("window.slipkins&&slipkins.setAdConfig&&slipkins.setAdConfig(" + Rc.gameConfigJson() + ")");
            billing.start();
            updates.check();
            Consent.gather(this, () -> { if (ads != null) ads.start(); });
        });
    }

    /** Runs a line of script in the page, from any thread. */
    private void js(String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == Updates.REQUEST_CODE && updates != null) updates.onResult(resultCode);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        noteReminderOpen(intent);
    }

    private void noteReminderOpen(Intent i) {
        if (i != null && "reminder".equals(i.getStringExtra("from"))) {
            Events.log(this, "reminder_open", new Bundle());
            i.removeExtra("from");
        }
    }

    // ---------- daily reminder permission ----------

    private boolean notificationsAllowed() {
        return getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    /** The player said yes in the game. On Android 13 and later this shows the system question first. */
    private void enableReminders() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            return;
        }
        finishReminders(notificationsAllowed());
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_NOTIFY) return;
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        finishReminders(granted && notificationsAllowed());
    }

    private void finishReminders(boolean ok) {
        if (ok) Reminder.setOn(this, true);
        Events.log(this, ok ? "reminder_on" : "reminder_denied", new Bundle());
        js("window.slipkins&&window.slipkins.notifyResult&&window.slipkins.notifyResult(" + ok + ")");
    }

    /** What the game page can ask of the app. Called on a background thread, so views are touched on the main one. */
    private final class Bridge {
        @JavascriptInterface
        public void logEvent(String name, String json) {
            Events.logJson(getApplicationContext(), name, json);
        }

        /** "on", "blocked" (turned on but notifications are off in the phone settings) or "off". */
        @JavascriptInterface
        public String remindState() {
            if (!Reminder.isOn(getApplicationContext())) return "off";
            return notificationsAllowed() ? "on" : "blocked";
        }

        @JavascriptInterface
        public void enableReminders() {
            runOnUiThread(MainActivity.this::enableReminders);
        }

        @JavascriptInterface
        public void dailyState(String last, int streak) {
            Reminder.saveDaily(getApplicationContext(), last, streak);
        }

        /** Page errors become non-fatal Crashlytics reports (at most 20 per launch). */
        @JavascriptInterface
        public void jsError(String message, String stack) {
            Log.w("SlipkinsPage", "page error: " + message);
            if (++jsErrors > 20) return;
            try { FirebaseCrashlytics.getInstance().recordException(new PageError(message, stack)); } catch (Exception e) { /* never let a report break the game */ }
        }

        /** True in the Play release build: the game then hides its demo shop, demo ads and demo tools (v3.16). */
        @JavascriptInterface
        public boolean storeBuild() {
            return !BuildConfig.DEBUG;
        }

        // ---------- ads (v3.18) ----------

        /** Switches, pacing and payouts from Remote Config, as JSON. */
        @JavascriptInterface
        public String adConfig() {
            return Rc.gameConfigJson();
        }

        /** Is an ad of this format ("rewarded" or "interstitial") loaded and ready to show now? */
        @JavascriptInterface
        public boolean adReady(String format) {
            return ads != null && ads.ready(format);
        }

        /** Shows an ad; the answer comes back as slipkins.adDone(id, shown, earned). */
        @JavascriptInterface
        public void showAd(String format, String placement, int id) {
            runOnUiThread(() -> { if (ads != null) ads.show(format, placement, id); else js("window.slipkins&&slipkins.adDone(" + id + ",false,false)"); });
        }

        /** The map's banner strip, in page pixels; on=false hides the banner. */
        @JavascriptInterface
        public void banner(boolean on, double left, double top, double width, double height, double innerWidth) {
            runOnUiThread(() -> { if (ads != null) ads.banner(on, left, top, width, height, innerWidth); });
        }

        /** Remove ads is owned: no interstitials or banners from now on, even if the page is cleared. */
        @JavascriptInterface
        public void setNoAds(boolean on) {
            runOnUiThread(() -> { if (ads != null && on) ads.setNoAds(true); });
        }

        /** True where the law asks for a way to change privacy choices (the game then shows the button). */
        @JavascriptInterface
        public boolean privacyOptionsRequired() {
            return Consent.optionsRequired(getApplicationContext());
        }

        @JavascriptInterface
        public void showPrivacyOptions() {
            runOnUiThread(() -> Consent.showOptions(MainActivity.this, () -> { if (ads != null) ads.applyPrivacy(); }));
        }

        /** Debug builds only: opens a network's own test screen ("max", "levelplay" or "gam"). */
        @JavascriptInterface
        public void adTestTool(String network) {
            if (BuildConfig.DEBUG) runOnUiThread(() -> { if (ads != null) ads.testTool(network); });
        }

        // ---------- purchases (v3.18) ----------

        /** True when this build can sell through Play and Remote Config has purchases on. */
        @JavascriptInterface
        public boolean iapAvailable() {
            return Billing.available();
        }

        /** The seven Play products with Play's own prices, as JSON; empty until Play answers (then slipkins.productsReady). */
        @JavascriptInterface
        public String products() {
            return billing == null ? "[]" : billing.productsJson();
        }

        /** Opens Play's checkout; the answer comes back as slipkins.purchaseDone(productId, status, token). */
        @JavascriptInterface
        public void buy(String productId) {
            runOnUiThread(() -> { if (billing != null) billing.buy(productId); });
        }

        /** The game saved the items for a purchase, so it is never granted twice. */
        @JavascriptInterface
        public void grantDone(String token) {
            if (billing != null && token != null && !token.isEmpty()) billing.grantDone(token);
        }

        /** Asks Play what the player owns; the answer comes back as slipkins.owned([...]). */
        @JavascriptInterface
        public void restore() {
            runOnUiThread(() -> { if (billing != null) billing.checkOwned(true); });
        }

        @JavascriptInterface
        public void setDark(boolean dark) {
            runOnUiThread(() -> applySystemBars(dark));
        }

        /**
         * The player's theme choice ("light", "dark", or "" for the phone's setting), written to disk at once.
         * The page also keeps it in its own save, but WebView storage is written to disk lazily, so a choice made
         * just before the app is closed (for example by an update) could be lost; this copy is the one that wins.
         */
        @JavascriptInterface
        public void saveTheme(String theme) {
            String t = "light".equals(theme) || "dark".equals(theme) ? theme : "";
            getSharedPreferences(PREFS_UI, MODE_PRIVATE).edit().putString("theme", t).commit();
        }

        /** The saved theme choice, or null when the player has never picked one in this app. */
        @JavascriptInterface
        public String savedTheme() {
            return getSharedPreferences(PREFS_UI, MODE_PRIVATE).getString("theme", null);
        }

        /** The game page has started: purchases waiting to be granted are handed over now. */

        @JavascriptInterface
        public void pageReady() {
            runOnUiThread(() -> { if (billing != null) billing.gameReady(); });
        }

        /** Debug builds only: post the reminder now, for testing. */
        @JavascriptInterface
        public boolean debugReminder() {
            return BuildConfig.DEBUG && Reminder.post(getApplicationContext(), true);
        }
    }

    /** An error from the game page, reported to Crashlytics with the page's own stack text. */
    static final class PageError extends Exception {
        PageError(String message, String stack) {
            super("Page: " + message + (stack != null && !stack.isEmpty() ? "\n" + (stack.length() > 2000 ? stack.substring(0, 2000) : stack) : ""));
        }
    }

    /** Pads the game so it sits between the status bar, cutout and navigation bar. */
    private void keepContentClearOfBars() {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int left, top, right, bottom;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = bars.left; top = bars.top; right = bars.right; bottom = bars.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
                DisplayCutout cut = insets.getDisplayCutout();
                if (cut != null) {
                    left = Math.max(left, cut.getSafeInsetLeft());
                    top = Math.max(top, cut.getSafeInsetTop());
                    right = Math.max(right, cut.getSafeInsetRight());
                    bottom = Math.max(bottom, cut.getSafeInsetBottom());
                }
            }
            v.setPadding(left, top, right, bottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    static final String PREFS_UI = "slipkins_ui";

    /** Dark icons on the light theme, light icons on the dark theme; the player's own theme choice wins over the phone's. */
    private void applySystemBars() {
        String t = getSharedPreferences(PREFS_UI, MODE_PRIVATE).getString("theme", "");
        boolean night = "dark".equals(t) || (!"light".equals(t) && (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
        applySystemBars(night);
    }

    /** v3.18: the page can pick light or dark itself (the player's theme button), so the bars follow the page. */
    @SuppressWarnings("deprecation")
    private void applySystemBars(boolean night) {
        Window w = getWindow();
        int bg = night ? 0xFF0B1C2E : 0xFFCFEEFA;
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        if (root != null) root.setBackgroundColor(bg);
        if (web != null) web.setBackgroundColor(bg);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(night ? 0 : mask, mask);
            }
        } else {
            int flags = w.getDecorView().getSystemUiVisibility();
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            flags = night ? (flags & ~light) : (flags | light);
            w.getDecorView().setSystemUiVisibility(flags);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Night mode switched while the game is open: recreate so the window theme, bar
        // colours and the page's prefers-color-scheme all switch together. Saved progress
        // lives in localStorage and survives this.
        int now = newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (now != nightMode) {
            nightMode = now;
            recreate();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        web.evaluateJavascript(BACK_JS, result -> {
            if (!"true".equals(result)) MainActivity.super.onBackPressed();
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        web.resumeTimers();
        if (ads != null) ads.onResume();
        if (updates != null) updates.onResume();
    }

    @Override
    protected void onPause() {
        if (ads != null) ads.onPause();
        web.onPause();
        web.pauseTimers();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (ads != null) { ads.destroy(); ads = null; }
        if (billing != null) { billing.destroy(); billing = null; }
        if (updates != null) { updates.destroy(); updates = null; }
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /** Serves the game's files from assets/www and keeps every other address out. */
    private final class AssetClient extends WebViewClient {
        private final Map<String, String> types = new HashMap<>();

        AssetClient() {
            types.put("html", "text/html");
            types.put("css", "text/css");
            types.put("js", "text/javascript");
            types.put("json", "application/json");
            types.put("woff2", "font/woff2");
            types.put("png", "image/png");
            types.put("svg", "image/svg+xml");
            types.put("txt", "text/plain");
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (!"https".equals(u.getScheme()) || !HOST.equals(u.getHost())) {
                // Nothing outside the app is ever loaded.
                return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                        new HashMap<>(), null);
            }
            String path = u.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) path = "/index.html";
            if (path.contains("..")) return notFound();
            try {
                InputStream in = getAssets().open(ASSET_ROOT + path);
                String ext = path.substring(path.lastIndexOf('.') + 1).toLowerCase();
                String mime = types.containsKey(ext) ? types.get(ext) : "application/octet-stream";
                String enc = mime.startsWith("text/") ? "utf-8" : null;
                Map<String, String> headers = new HashMap<>();
                headers.put("Cache-Control", "no-cache");
                return new WebResourceResponse(mime, enc, 200, "OK", headers, in);
            } catch (IOException e) {
                return notFound();
            }
        }

        private WebResourceResponse notFound() {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                    new HashMap<>(), null);
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            // Stay on the game page; ignore any other navigation.
            return !HOST.equals(req.getUrl().getHost());
        }
    }
}
