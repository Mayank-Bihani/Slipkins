package com.neurodicted.slipkins;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.applovin.mediation.MaxAd;
import com.applovin.mediation.MaxAdListener;
import com.applovin.mediation.MaxAdViewAdListener;
import com.applovin.mediation.MaxError;
import com.applovin.mediation.MaxReward;
import com.applovin.mediation.MaxRewardedAdListener;
import com.applovin.mediation.ads.MaxAdView;
import com.applovin.mediation.ads.MaxInterstitialAd;
import com.applovin.mediation.ads.MaxRewardedAd;
import com.applovin.sdk.AppLovinMediationProvider;
import com.applovin.sdk.AppLovinPrivacySettings;
import com.applovin.sdk.AppLovinSdk;
import com.applovin.sdk.AppLovinSdkInitializationConfiguration;
import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdValue;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.BaseAdView;
import com.google.android.gms.ads.admanager.AdManagerAdRequest;
import com.google.android.gms.ads.admanager.AdManagerAdView;
import com.google.android.gms.ads.admanager.AdManagerInterstitialAd;
import com.google.android.gms.ads.admanager.AdManagerInterstitialAdLoadCallback;
import com.google.android.gms.ads.AdapterResponseInfo;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.RequestConfiguration;
import com.google.android.gms.ads.ResponseInfo;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import com.google.android.gms.ads.rewarded.RewardedAd;
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback;
import com.google.firebase.crashlytics.FirebaseCrashlytics;
import com.unity3d.mediation.LevelPlay;
import com.unity3d.mediation.LevelPlayAdError;
import com.unity3d.mediation.LevelPlayAdInfo;
import com.unity3d.mediation.LevelPlayAdSize;
import com.unity3d.mediation.LevelPlayConfiguration;
import com.unity3d.mediation.LevelPlayInitError;
import com.unity3d.mediation.LevelPlayInitListener;
import com.unity3d.mediation.LevelPlayInitRequest;
import com.unity3d.mediation.banner.LevelPlayBannerAdView;
import com.unity3d.mediation.banner.LevelPlayBannerAdViewListener;
import com.unity3d.mediation.interstitial.LevelPlayInterstitialAd;
import com.unity3d.mediation.interstitial.LevelPlayInterstitialAdListener;
import com.unity3d.mediation.rewarded.LevelPlayReward;
import com.unity3d.mediation.rewarded.LevelPlayRewardedAd;
import com.unity3d.mediation.rewarded.LevelPlayRewardedAdListener;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Real ads (v3.18): three mediations in a chain, AppLovin MAX, then ironSource LevelPlay, then Google AdMob.
 * The order for each format comes from Remote Config (ads_chain_rewarded, ads_chain_interstitial, ads_chain_banner).
 * When the first network has no ad (or takes longer than the timeout) the next one is asked; when all three fail
 * the chain is tried again after 30, 60, then every 120 seconds. One rewarded and one interstitial stay loaded.
 *
 * Ids come from android/monetization.properties. A network whose ids are still TODO_ placeholders is skipped, except
 * that debug builds use Google's public AdMob test units, so a debug APK always has test ads to show.
 */
final class Ads {
    interface Host {
        Activity activity();
        /** Runs JavaScript in the game page (on the main thread). */
        void js(String code);
        /** The layout the banner floats in, above the game. */
        FrameLayout overlay();
        /** The game view, for turning page pixels into screen pixels. */
        View web();
    }

    static final String MAX = "max", LP = "levelplay", ADMOB = "admob";
    static final String RV = "rewarded", IN = "interstitial", BN = "banner";
    private static final String TAG = "SlipkinsAds";
    private static final String PREFS = "slipkins_ads";
    private static final int[] RETRY_SEC = {30, 60, 120};

    // Google's public test units: they always fill and never pay. Debug builds always use these for the
    // Google layer, so taps while testing never reach the real Google account. AdMob or Ad Manager ones,
    // to match how the build is set up (see GOOGLE_AD_MANAGER in app/build.gradle).
    private static final String TEST_ADMOB_RV = "ca-app-pub-3940256099942544/5224354917";
    private static final String TEST_ADMOB_IN = "ca-app-pub-3940256099942544/1033173712";
    private static final String TEST_ADMOB_BN = "ca-app-pub-3940256099942544/6300978111";
    private static final String TEST_GAM_RV = "/21775744923/example/rewarded";
    private static final String TEST_GAM_IN = "/21775744923/example/interstitial";
    private static final String TEST_GAM_BN = "/21775744923/example/fixed-size-banner";
    /** The Google layer's name in events: Google Ad Manager unit paths start with "/". */
    static final String GOOGLE_NAME = BuildConfig.GOOGLE_AD_MANAGER ? "Google Ad Manager" : "AdMob";
    static boolean gamUnit(String u) { return u != null && u.startsWith("/"); }

    private final Host host;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Each SDK starts once per app process, even if the screen is rebuilt (for example on a dark mode switch).
    private static final Map<String, Integer> netState = new HashMap<>(); // 0 not started, 1 starting, 2 ready, 3 failed
    private static final Map<String, List<Runnable[]>> netWaiting = new HashMap<>();
    private static Ads current;
    private final Full rewarded, interstitial;
    private final Banner banner;
    private boolean started, destroyed;
    private String placement = "";

    Ads(Host host) {
        this.host = host;
        this.app = host.activity().getApplicationContext();
        rewarded = new Full(RV);
        interstitial = new Full(IN);
        banner = new Banner();
        current = this;
    }

    // ---------------------------------------------------------------- ids and settings

    static boolean set(String v) {
        return v != null && !v.trim().isEmpty() && !v.startsWith("TODO_");
    }

    /** The ad unit id for a network and format, or null when that network must be skipped. */
    static String unit(String net, String fmt) {
        String v;
        switch (net) {
            case MAX:
                if (!set(BuildConfig.MAX_SDKKEY)) return null;
                v = RV.equals(fmt) ? BuildConfig.MAX_REWARDED : IN.equals(fmt) ? BuildConfig.MAX_INTERSTITIAL : BuildConfig.MAX_BANNER;
                return set(v) ? v : null;
            case LP:
                if (!set(BuildConfig.LEVELPLAY_APPKEY)) return null;
                v = RV.equals(fmt) ? BuildConfig.LEVELPLAY_REWARDED : IN.equals(fmt) ? BuildConfig.LEVELPLAY_INTERSTITIAL : BuildConfig.LEVELPLAY_BANNER;
                return set(v) ? v : null;
            case ADMOB:
                // A debug build always uses Google's test units; a Play build uses the real ones, or skips Google.
                if (BuildConfig.DEBUG) {
                    if (BuildConfig.GOOGLE_AD_MANAGER) return RV.equals(fmt) ? TEST_GAM_RV : IN.equals(fmt) ? TEST_GAM_IN : TEST_GAM_BN;
                    return RV.equals(fmt) ? TEST_ADMOB_RV : IN.equals(fmt) ? TEST_ADMOB_IN : TEST_ADMOB_BN;
                }
                v = RV.equals(fmt) ? BuildConfig.ADMOB_REWARDED : IN.equals(fmt) ? BuildConfig.ADMOB_INTERSTITIAL : BuildConfig.ADMOB_BANNER;
                if (!set(v)) return null;
                // Ad Manager paths need the Ad Manager setup, AdMob ids need the AdMob app id.
                return gamUnit(v) == BuildConfig.GOOGLE_AD_MANAGER ? v : null;
            default:
                return null;
        }
    }

    static boolean formatOn(String fmt) {
        return Rc.bool("ads_enabled") && Rc.bool("ads_" + fmt + "_enabled");
    }

    /** The networks to try for a format, in Remote Config order, without switched-off or unconfigured ones. */
    static List<String> chain(String fmt) {
        List<String> out = new ArrayList<>();
        List<String> off = Rc.list("ads_disabled_networks");
        if (off.contains("gam") || off.contains("google")) off.add(ADMOB);
        for (String n : Rc.list("ads_chain_" + fmt)) {
            if ("gam".equals(n) || "google".equals(n)) n = ADMOB; // the Google layer answers to admob, gam or google
            if ((MAX.equals(n) || LP.equals(n) || ADMOB.equals(n)) && !off.contains(n) && !out.contains(n) && unit(n, fmt) != null) out.add(n);
        }
        return out;
    }

    private SharedPreferences prefs() {
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Remove ads owners never get interstitials or banners. Rewarded ads stay, since players choose them. */
    boolean noAds() {
        return prefs().getBoolean("no_ads", false);
    }

    void setNoAds(boolean on) {
        prefs().edit().putBoolean("no_ads", on).apply();
        if (on) banner.destroyView();
    }

    /** After any purchase, no interstitial for inter_quiet_after_purchase_hours (24 by default). */
    void purchaseMade() {
        prefs().edit().putLong("last_purchase", System.currentTimeMillis()).apply();
    }

    private boolean inPurchaseQuiet() {
        long last = prefs().getLong("last_purchase", 0);
        return last > 0 && System.currentTimeMillis() - last < Rc.num("inter_quiet_after_purchase_hours") * 3600_000L;
    }

    // ---------------------------------------------------------------- start

    /** Called once consent is known. Starts the first network of each chain and preloads. */
    void start() {
        if (started || destroyed) return;
        started = true;
        applyPrivacy();
        if (!Rc.bool("ads_enabled")) { Log.d(TAG, "ads switched off in Remote Config"); return; }
        if (formatOn(RV)) rewarded.load();
        if (formatOn(IN) && !noAds()) interstitial.load();
        Log.d(TAG, "chains: rewarded " + chain(RV) + ", interstitial " + chain(IN) + ", banner " + chain(BN));
    }

    /** Consent for MAX and LevelPlay (AdMob reads the saved IAB answer itself). Also after "Privacy choices". */
    void applyPrivacy() {
        try {
            if (Consent.gdprApplies(app)) {
                boolean ok = Consent.gdprStorageConsent(app);
                AppLovinPrivacySettings.setHasUserConsent(ok, app);
                LevelPlay.setConsent(ok);
            }
            if (Consent.usOptOut(app)) {
                AppLovinPrivacySettings.setDoNotSell(true, app);
                LevelPlay.setMetaData("do_not_sell", "true");
            }
        } catch (Throwable t) {
            Log.w(TAG, "privacy settings", t);
        }
    }

    private void startNet(String net, Runnable ok, Runnable fail) {
        Integer st = netState.get(net);
        int s = st == null ? 0 : st;
        if (s == 2) { ok.run(); return; }
        if (s == 3) { fail.run(); return; }
        List<Runnable[]> w = netWaiting.get(net);
        if (w == null) { w = new ArrayList<>(); netWaiting.put(net, w); }
        w.add(new Runnable[]{ok, fail});
        if (s == 1) return;
        netState.put(net, 1);
        Log.d(TAG, "starting " + net);
        try {
            switch (net) {
                case MAX: {
                    AppLovinSdkInitializationConfiguration cfg = AppLovinSdkInitializationConfiguration.builder(BuildConfig.MAX_SDKKEY)
                            .setMediationProvider(AppLovinMediationProvider.MAX)
                            .setTestDeviceAdvertisingIds(Rc.list("ads_test_devices"))
                            .build();
                    AppLovinSdk.getInstance(app).initialize(cfg, c -> main.post(() -> netDone(MAX, true)));
                    break;
                }
                case LP: {
                    if (BuildConfig.DEBUG) LevelPlay.setMetaData("is_test_suite", "enable");
                    LevelPlay.addImpressionDataListener(d -> main.post(() -> { if (current != null) current.revenue("ironSource", d.getAdNetwork(),
                            lpFormat(d.getAdFormat()), d.getMediationAdUnitName(), d.getRevenue() == null ? 0 : d.getRevenue(), "USD"); }));
                    LevelPlay.init(app, new LevelPlayInitRequest.Builder(BuildConfig.LEVELPLAY_APPKEY).build(), new LevelPlayInitListener() {
                        @Override public void onInitSuccess(LevelPlayConfiguration c) { main.post(() -> netDone(LP, true)); }
                        @Override public void onInitFailed(LevelPlayInitError e) {
                            Log.w(TAG, "LevelPlay start failed: " + e.getErrorMessage());
                            main.post(() -> netDone(LP, false));
                        }
                    });
                    break;
                }
                case ADMOB: {
                    List<String> tests = Rc.list("ads_test_devices_admob");
                    // AdMob ids are case sensitive, so read them again without lowercasing.
                    List<String> exact = new ArrayList<>();
                    for (String t : Rc.str("ads_test_devices_admob").split(",")) if (!t.trim().isEmpty()) exact.add(t.trim());
                    if (!tests.isEmpty()) MobileAds.setRequestConfiguration(new RequestConfiguration.Builder().setTestDeviceIds(exact).build());
                    new Thread(() -> MobileAds.initialize(app, s2 -> main.post(() -> netDone(ADMOB, true))), "admob-start").start();
                    break;
                }
                default:
                    netDone(net, false);
            }
        } catch (Throwable t) {
            Log.w(TAG, net + " not started", t);
            netDone(net, false);
        }
    }

    private static void netDone(String net, boolean ok) {
        Integer st = netState.get(net);
        if (st != null && st >= 2) return;
        netState.put(net, ok ? 2 : 3);
        if (current != null) Events.log(current.app, "ad_network_start", Events.of("network", net, "ok", ok ? 1 : 0));
        List<Runnable[]> w = netWaiting.remove(net);
        if (w != null) for (Runnable[] r : w) r[ok ? 0 : 1].run();
    }

    private static String lpFormat(String f) {
        if (f == null) return "";
        String s = f.toLowerCase();
        return s.contains("reward") ? RV : s.contains("inter") ? IN : s.contains("banner") ? BN : s;
    }

    // ---------------------------------------------------------------- events

    private void revenue(String platform, String source, String fmt, String unitName, double value, String currency) {
        Bundle b = new Bundle();
        b.putString("ad_platform", platform);
        b.putString("ad_source", source == null ? "" : source);
        b.putString("ad_format", fmt == null ? "" : fmt);
        b.putString("ad_unit_name", unitName == null ? "" : unitName);
        b.putString("placement", BN.equals(fmt) ? "map" : placement);
        b.putDouble("value", value);
        b.putString("currency", currency == null || currency.isEmpty() ? "USD" : currency);
        Events.log(app, "ad_impression", b);
    }

    private void ev(String name, Object... kv) {
        Events.log(app, name, Events.of(kv));
    }

    private void loading(String net, String fmt) {
        try { FirebaseCrashlytics.getInstance().setCustomKey("ad_loading", net + ":" + fmt); } catch (Exception ignored) {}
    }

    private void pushReady(String fmt, boolean ready) {
        host.js("window.slipkins&&slipkins.adReadyChanged&&slipkins.adReadyChanged('" + fmt + "'," + ready + ")");
    }

    // ---------------------------------------------------------------- bridge entry points

    boolean ready(String fmt) {
        if (RV.equals(fmt)) return formatOn(RV) && rewarded.isReady();
        if (IN.equals(fmt)) return formatOn(IN) && !noAds() && interstitial.isReady();
        return false;
    }

    /** The game asks for an ad; it always hears back through slipkins.adDone(id, shown, earned). */
    void show(String kind, String where, int id) {
        boolean rv = RV.equals(kind);
        if (rv ? !formatOn(RV) : (!formatOn(IN) || noAds() || inPurchaseQuiet())) {
            adDone(id, false, false);
            return;
        }
        (rv ? rewarded : interstitial).show(where, id);
    }

    void banner(boolean on, double left, double top, double width, double height, double innerWidth) {
        banner.place(on && formatOn(BN) && !noAds(), left, top, width, height, innerWidth);
    }

    void adDone(int id, boolean shown, boolean earned) {
        host.js("window.slipkins&&slipkins.adDone(" + id + "," + shown + "," + earned + ")");
    }

    /** Debug builds only: each network's own test screen (MAX mediation debugger, LevelPlay test suite, AdMob ad inspector). */
    void testTool(String net) {
        if (!BuildConfig.DEBUG) return;
        Activity a = host.activity();
        startNet(net, () -> {
            try {
                if (MAX.equals(net)) AppLovinSdk.getInstance(app).showMediationDebugger();
                else if (LP.equals(net)) LevelPlay.launchTestSuite(a);
                else if (ADMOB.equals(net)) MobileAds.openAdInspector(a, e -> { if (e != null) Log.w(TAG, "ad inspector: " + e.getMessage()); });
            } catch (Throwable t) {
                Log.w(TAG, "test tool " + net, t);
            }
        }, () -> Log.w(TAG, net + " could not start, so its test tool cannot open (are its ids set?)"));
    }

    void onPause() { banner.pause(); }

    void onResume() { banner.resume(); }

    void destroy() {
        destroyed = true;
        if (current == this) current = null;
        main.removeCallbacksAndMessages(null);
        banner.destroyView();
    }

    // ---------------------------------------------------------------- full-screen ads

    /** One loaded full-screen ad from one network. */
    private abstract class Slot {
        final String net, fmt, unit;
        Slot(String net, String fmt) { this.net = net; this.fmt = fmt; this.unit = unit(net, fmt); }
        abstract void load();
        abstract boolean ready();
        abstract void show(Activity a, String where);
        Full owner() { return RV.equals(fmt) ? rewarded : interstitial; }
    }

    private final class MaxSlot extends Slot {
        MaxRewardedAd rv;
        MaxInterstitialAd in;

        MaxSlot(String fmt) {
            super(MAX, fmt);
            MaxAdListener base = new MaxRewardedAdListener() {
                @Override public void onAdLoaded(MaxAd ad) { owner().loaded(MaxSlot.this); }
                @Override public void onAdLoadFailed(String u, MaxError e) { owner().failed(MaxSlot.this, "max_" + e.getCode()); }
                @Override public void onAdDisplayed(MaxAd ad) { owner().shown(MaxSlot.this, ad.getNetworkName()); }
                @Override public void onAdDisplayFailed(MaxAd ad, MaxError e) { owner().showFailed(MaxSlot.this, "max_" + e.getCode()); }
                @Override public void onAdHidden(MaxAd ad) { owner().closed(MaxSlot.this); }
                @Override public void onAdClicked(MaxAd ad) {}
                @Override public void onUserRewarded(MaxAd ad, MaxReward r) { owner().rewarded(MaxSlot.this); }
            };
            if (RV.equals(fmt)) {
                rv = MaxRewardedAd.getInstance(unit, app);
                rv.setListener((MaxRewardedAdListener) base);
                rv.setRevenueListener(ad -> revenue("appLovin", ad.getNetworkName(), RV, ad.getAdUnitId(), ad.getRevenue(), "USD"));
            } else {
                in = new MaxInterstitialAd(unit, app);
                in.setListener(base);
                in.setRevenueListener(ad -> revenue("appLovin", ad.getNetworkName(), IN, ad.getAdUnitId(), ad.getRevenue(), "USD"));
            }
        }

        @Override void load() { if (rv != null) rv.loadAd(); else in.loadAd(); }
        @Override boolean ready() { return rv != null ? rv.isReady() : in.isReady(); }
        @Override void show(Activity a, String where) { if (rv != null) rv.showAd(where, a); else in.showAd(where, a); }
    }

    private final class LpSlot extends Slot {
        LevelPlayRewardedAd rv;
        LevelPlayInterstitialAd in;

        LpSlot(String fmt) {
            super(LP, fmt);
            if (RV.equals(fmt)) {
                rv = new LevelPlayRewardedAd(unit);
                rv.setListener(new LevelPlayRewardedAdListener() {
                    @Override public void onAdLoaded(LevelPlayAdInfo i) { owner().loaded(LpSlot.this); }
                    @Override public void onAdLoadFailed(LevelPlayAdError e) { owner().failed(LpSlot.this, "levelplay_" + e.getErrorCode()); }
                    @Override public void onAdDisplayed(LevelPlayAdInfo i) { owner().shown(LpSlot.this, i.getAdNetwork()); }
                    @Override public void onAdDisplayFailed(LevelPlayAdError e, LevelPlayAdInfo i) { owner().showFailed(LpSlot.this, "levelplay_" + e.getErrorCode()); }
                    @Override public void onAdRewarded(LevelPlayReward r, LevelPlayAdInfo i) { owner().rewarded(LpSlot.this); }
                    @Override public void onAdClosed(LevelPlayAdInfo i) { owner().closed(LpSlot.this); }
                });
            } else {
                in = new LevelPlayInterstitialAd(unit);
                in.setListener(new LevelPlayInterstitialAdListener() {
                    @Override public void onAdLoaded(LevelPlayAdInfo i) { owner().loaded(LpSlot.this); }
                    @Override public void onAdLoadFailed(LevelPlayAdError e) { owner().failed(LpSlot.this, "levelplay_" + e.getErrorCode()); }
                    @Override public void onAdDisplayed(LevelPlayAdInfo i) { owner().shown(LpSlot.this, i.getAdNetwork()); }
                    @Override public void onAdDisplayFailed(LevelPlayAdError e, LevelPlayAdInfo i) { owner().showFailed(LpSlot.this, "levelplay_" + e.getErrorCode()); }
                    @Override public void onAdClosed(LevelPlayAdInfo i) { owner().closed(LpSlot.this); }
                });
            }
        }

        @Override void load() { if (rv != null) rv.loadAd(); else in.loadAd(); }
        @Override boolean ready() { return rv != null ? rv.isAdReady() : in.isAdReady(); }
        @Override void show(Activity a, String where) { if (rv != null) rv.showAd(a); else in.showAd(a); }
    }

    private final class AdmobSlot extends Slot {
        RewardedAd rv;
        InterstitialAd in;
        boolean busy;

        AdmobSlot(String fmt) { super(ADMOB, fmt); }

        @Override void load() {
            if (busy) return;
            busy = true;
            boolean gam = gamUnit(unit);
            AdRequest req = gam ? new AdManagerAdRequest.Builder().build() : new AdRequest.Builder().build();
            if (RV.equals(fmt)) {
                RewardedAd.load(app, unit, req, new RewardedAdLoadCallback() {
                    @Override public void onAdLoaded(RewardedAd ad) { busy = false; rv = ad; prepare(ad.getResponseInfo()); ad.setFullScreenContentCallback(callbacks()); ad.setOnPaidEventListener(v -> paid(v, ad.getResponseInfo())); owner().loaded(AdmobSlot.this); }
                    @Override public void onAdFailedToLoad(LoadAdError e) { busy = false; owner().failed(AdmobSlot.this, "admob_" + e.getCode()); }
                });
            } else if (gam) {
                AdManagerInterstitialAd.load(app, unit, (AdManagerAdRequest) req, new AdManagerInterstitialAdLoadCallback() {
                    @Override public void onAdLoaded(AdManagerInterstitialAd ad) { busy = false; in = ad; prepare(ad.getResponseInfo()); ad.setFullScreenContentCallback(callbacks()); ad.setOnPaidEventListener(v -> paid(v, ad.getResponseInfo())); owner().loaded(AdmobSlot.this); }
                    @Override public void onAdFailedToLoad(LoadAdError e) { busy = false; owner().failed(AdmobSlot.this, "admob_" + e.getCode()); }
                });
            } else {
                InterstitialAd.load(app, unit, req, new InterstitialAdLoadCallback() {
                    @Override public void onAdLoaded(InterstitialAd ad) { busy = false; in = ad; prepare(ad.getResponseInfo()); ad.setFullScreenContentCallback(callbacks()); ad.setOnPaidEventListener(v -> paid(v, ad.getResponseInfo())); owner().loaded(AdmobSlot.this); }
                    @Override public void onAdFailedToLoad(LoadAdError e) { busy = false; owner().failed(AdmobSlot.this, "admob_" + e.getCode()); }
                });
            }
        }

        private String source;

        private void prepare(ResponseInfo info) {
            source = GOOGLE_NAME;
            try {
                AdapterResponseInfo a = info == null ? null : info.getLoadedAdapterResponseInfo();
                if (a != null && a.getAdSourceName() != null) source = a.getAdSourceName();
            } catch (Exception ignored) {}
        }

        private void paid(AdValue v, ResponseInfo info) {
            main.post(() -> revenue(GOOGLE_NAME, source, fmt, unit, v.getValueMicros() / 1_000_000.0, v.getCurrencyCode()));
        }

        private FullScreenContentCallback callbacks() {
            return new FullScreenContentCallback() {
                @Override public void onAdShowedFullScreenContent() { owner().shown(AdmobSlot.this, source); }
                @Override public void onAdFailedToShowFullScreenContent(AdError e) { rv = null; in = null; owner().showFailed(AdmobSlot.this, "admob_" + e.getCode()); }
                @Override public void onAdDismissedFullScreenContent() { rv = null; in = null; owner().closed(AdmobSlot.this); }
            };
        }

        @Override boolean ready() { return rv != null || in != null; }

        @Override void show(Activity a, String where) {
            if (rv != null) rv.show(a, item -> owner().rewarded(AdmobSlot.this));
            else if (in != null) in.show(a);
        }
    }

    /** Loads, keeps and shows one full-screen format, walking the chain on no-fill or timeout. */
    private final class Full {
        final String fmt;
        final Map<String, Slot> slots = new HashMap<>();
        List<String> order = new ArrayList<>();
        int idx, token, rounds;
        boolean loading, showing, earned, shownNow;
        Slot readySlot, showSlot;
        int showId;
        Runnable timeout, retry;

        Full(String fmt) { this.fmt = fmt; }

        private Slot slot(String net) {
            Slot s = slots.get(net);
            if (s == null) {
                s = MAX.equals(net) ? new MaxSlot(fmt) : LP.equals(net) ? new LpSlot(fmt) : new AdmobSlot(fmt);
                slots.put(net, s);
            }
            return s;
        }

        boolean isReady() {
            if (readySlot != null && readySlot.ready()) return true;
            for (Slot s : slots.values()) if (s.ready()) return true;
            return false;
        }

        void load() {
            if (destroyed || loading || showing || isReady() || !formatOn(fmt)) return;
            if (IN.equals(fmt) && noAds()) return;
            if (retry != null) { main.removeCallbacks(retry); retry = null; }
            order = chain(fmt);
            if (order.isEmpty()) { Log.d(TAG, "no network set up for " + fmt); return; }
            loading = true;
            idx = 0;
            attempt();
        }

        private void attempt() {
            if (idx >= order.size()) { allFailed(); return; }
            final String net = order.get(idx);
            final int t = ++token;
            long sec = Math.max(3, Rc.num("ads_timeout_fullscreen_sec"));
            timeout = () -> { if (t == token && loading) next(net, "timeout"); };
            main.postDelayed(timeout, sec * 1000);
            startNet(net, () -> {
                if (t != token || !loading) return;
                Slot s = slot(net);
                if (s.ready()) { loaded(s); return; }
                loading(net, fmt);
                ev("ad_request", "ad_format", fmt, "network", net);
                s.load();
            }, () -> { if (t == token && loading) next(net, "start_failed"); });
        }

        private void next(String net, String reason) {
            if (timeout != null) main.removeCallbacks(timeout);
            ev("ad_load_failed", "ad_format", fmt, "network", net, "reason", reason);
            idx++;
            if (idx < order.size()) ev("ad_fallback", "ad_format", fmt, "from", net, "to", order.get(idx), "reason", reason);
            attempt();
        }

        private void allFailed() {
            loading = false;
            int wait = RETRY_SEC[Math.min(rounds, RETRY_SEC.length - 1)];
            rounds++;
            Log.d(TAG, fmt + ": every network failed, trying again in " + wait + " s");
            retry = this::load;
            main.postDelayed(retry, wait * 1000L);
        }

        void loaded(Slot s) {
            main.post(() -> {
                if (readySlot == null || !readySlot.ready()) readySlot = s;
                if (loading) {
                    loading = false;
                    token++;
                    if (timeout != null) main.removeCallbacks(timeout);
                }
                rounds = 0;
                Log.d(TAG, fmt + " ready from " + s.net);
                pushReady(fmt, true);
            });
        }

        void failed(Slot s, String reason) {
            main.post(() -> {
                if (loading && idx < order.size() && order.get(idx).equals(s.net)) next(s.net, reason);
            });
        }

        void show(String where, int id) {
            Slot s = readySlot != null && readySlot.ready() ? readySlot : null;
            if (s == null) for (String n : chain(fmt)) { Slot x = slots.get(n); if (x != null && x.ready()) { s = x; break; } }
            if (s == null || showing) {
                ev("ad_not_ready", "ad_format", fmt, "placement", where);
                adDone(id, false, false);
                load();
                return;
            }
            showing = true;
            earned = false;
            shownNow = false;
            showSlot = s;
            showId = id;
            placement = where;
            try {
                s.show(host.activity(), where);
            } catch (Throwable t) {
                Log.w(TAG, "show " + fmt, t);
                showFailed(s, "exception");
            }
        }

        void shown(Slot s, String source) {
            main.post(() -> {
                shownNow = true;
                ev("ad_shown", "ad_format", fmt, "network", s.net, "ad_source", source == null ? "" : source, "placement", placement);
            });
        }

        void rewarded(Slot s) {
            main.post(() -> {
                if (!earned) ev("ad_reward", "ad_format", fmt, "network", s.net, "placement", placement);
                earned = true;
            });
        }

        void showFailed(Slot s, String reason) {
            main.post(() -> {
                if (!showing || s != showSlot) return;
                ev("ad_show_failed", "ad_format", fmt, "network", s.net, "reason", reason, "placement", placement);
                finish(false);
            });
        }

        void closed(Slot s) {
            // Some networks report the reward a moment after the close, so wait half a second before deciding.
            main.postDelayed(() -> {
                if (!showing || s != showSlot) return;
                if (RV.equals(fmt) && !earned) ev("ad_closed_early", "ad_format", fmt, "network", s.net, "placement", placement);
                finish(true);
            }, 500);
        }

        private void finish(boolean shown) {
            showing = false;
            if (readySlot == showSlot) readySlot = null;
            showSlot = null;
            pushReady(fmt, isReady());
            adDone(showId, shown || shownNow, RV.equals(fmt) && earned);
            load();
        }
    }

    // ---------------------------------------------------------------- banner

    /** The 320x50 banner on the map screen, floated over the strip the game leaves for it. */
    private final class Banner {
        FrameLayout box;
        View view;
        String viewNet;
        List<String> order = new ArrayList<>();
        int idx, token, rounds;
        boolean want, loading, paused;
        Runnable timeout, retry;

        void place(boolean on, double left, double top, double width, double height, double innerWidth) {
            want = on;
            if (!on) {
                if (box != null) box.setVisibility(View.GONE);
                refresh(false);
                return;
            }
            View web = host.web();
            if (web.getWidth() == 0 || innerWidth <= 0) return;
            double scale = web.getWidth() / innerWidth;
            if (box == null) {
                box = new FrameLayout(host.activity());
                host.overlay().addView(box);
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams((int) Math.round(width * scale), (int) Math.round(height * scale));
            // The overlay and the game view share the same padded frame, so page pixels only need scaling.
            lp.leftMargin = (int) Math.round(left * scale);
            lp.topMargin = (int) Math.round(top * scale);
            lp.gravity = Gravity.TOP | Gravity.START;
            box.setLayoutParams(lp);
            box.setVisibility(View.VISIBLE);
            box.bringToFront();
            if (view == null) load(); else refresh(true);
        }

        private void refresh(boolean on) {
            if (view instanceof MaxAdView) { if (on) ((MaxAdView) view).startAutoRefresh(); else ((MaxAdView) view).stopAutoRefresh(); }
            else if (view instanceof LevelPlayBannerAdView) { if (on) ((LevelPlayBannerAdView) view).resumeAutoRefresh(); else ((LevelPlayBannerAdView) view).pauseAutoRefresh(); }
            else if (view instanceof BaseAdView) { if (on) ((BaseAdView) view).resume(); else ((BaseAdView) view).pause(); }
        }

        void pause() { paused = true; refresh(false); }

        void resume() { paused = false; if (want) refresh(true); }

        void load() {
            if (destroyed || loading || view != null || !want) return;
            if (retry != null) { main.removeCallbacks(retry); retry = null; }
            order = chain(BN);
            if (order.isEmpty()) return;
            loading = true;
            idx = 0;
            attempt();
        }

        private void attempt() {
            if (idx >= order.size()) {
                loading = false;
                int wait = RETRY_SEC[Math.min(rounds, RETRY_SEC.length - 1)];
                rounds++;
                retry = this::load;
                main.postDelayed(retry, wait * 1000L);
                return;
            }
            final String net = order.get(idx);
            final int t = ++token;
            timeout = () -> { if (t == token && loading) next(net, "timeout"); };
            main.postDelayed(timeout, Math.max(3, Rc.num("ads_timeout_banner_sec")) * 1000);
            startNet(net, () -> {
                if (t != token || !loading) return;
                loading(net, BN);
                ev("ad_request", "ad_format", BN, "network", net);
                try { create(net, t); } catch (Throwable e) { Log.w(TAG, "banner " + net, e); next(net, "exception"); }
            }, () -> { if (t == token && loading) next(net, "start_failed"); });
        }

        private void next(String net, String reason) {
            if (timeout != null) main.removeCallbacks(timeout);
            destroyView();
            ev("ad_load_failed", "ad_format", BN, "network", net, "reason", reason);
            idx++;
            if (idx < order.size()) ev("ad_fallback", "ad_format", BN, "from", net, "to", order.get(idx), "reason", reason);
            attempt();
        }

        private void ok(String net, int t) {
            main.post(() -> {
                if (t != token || !loading) return;
                loading = false;
                rounds = 0;
                if (timeout != null) main.removeCallbacks(timeout);
                if (view != null) view.setVisibility(View.VISIBLE);
                if (!want || paused) refresh(false);
                ev("ad_shown", "ad_format", BN, "network", net, "placement", "map");
            });
        }

        private void bad(String net, int t, String reason) {
            main.post(() -> { if (t == token && loading) next(net, reason); });
        }

        private void create(String net, int t) {
            Activity a = host.activity();
            String u = unit(net, BN);
            float d = a.getResources().getDisplayMetrics().density;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(320 * d), Math.round(50 * d), Gravity.CENTER);
            View v;
            if (MAX.equals(net)) {
                MaxAdView m = new MaxAdView(u, a);
                m.setExtraParameter("adaptive_banner", "false"); // fixed 320x50, the size of the strip the game leaves
                m.setListener(new MaxAdViewAdListener() {
                    @Override public void onAdLoaded(MaxAd ad) { ok(MAX, t); }
                    @Override public void onAdLoadFailed(String unitId, MaxError e) {
                        // MAX keeps refreshing by itself; only a failure before the first ad moves down the chain.
                        bad(MAX, t, "max_" + e.getCode());
                    }
                    @Override public void onAdDisplayed(MaxAd ad) {}
                    @Override public void onAdHidden(MaxAd ad) {}
                    @Override public void onAdClicked(MaxAd ad) {}
                    @Override public void onAdDisplayFailed(MaxAd ad, MaxError e) {}
                    @Override public void onAdExpanded(MaxAd ad) {}
                    @Override public void onAdCollapsed(MaxAd ad) {}
                });
                m.setRevenueListener(ad -> revenue("appLovin", ad.getNetworkName(), BN, ad.getAdUnitId(), ad.getRevenue(), "USD"));
                v = m;
                box.addView(v, lp);
                m.loadAd();
            } else if (LP.equals(net)) {
                LevelPlayBannerAdView b = new LevelPlayBannerAdView(a, u,
                        new LevelPlayBannerAdView.Config.Builder().setAdSize(LevelPlayAdSize.BANNER).build());
                b.setBannerListener(new LevelPlayBannerAdViewListener() {
                    @Override public void onAdLoaded(LevelPlayAdInfo i) { ok(LP, t); }
                    @Override public void onAdLoadFailed(LevelPlayAdError e) { bad(LP, t, "levelplay_" + e.getErrorCode()); }
                });
                v = b;
                box.addView(v, lp);
                b.loadAd();
            } else {
                BaseAdView g;
                if (gamUnit(u)) { AdManagerAdView m = new AdManagerAdView(a); m.setAdSizes(AdSize.BANNER); g = m; }
                else { AdView m = new AdView(a); m.setAdSize(AdSize.BANNER); g = m; }
                g.setAdUnitId(u);
                g.setAdListener(new AdListener() {
                    @Override public void onAdLoaded() { ok(ADMOB, t); }
                    @Override public void onAdFailedToLoad(LoadAdError e) { bad(ADMOB, t, "admob_" + e.getCode()); }
                });
                g.setOnPaidEventListener(val -> main.post(() -> revenue(GOOGLE_NAME, GOOGLE_NAME, BN, u, val.getValueMicros() / 1_000_000.0, val.getCurrencyCode())));
                v = g;
                box.addView(v, lp);
                if (g instanceof AdManagerAdView) ((AdManagerAdView) g).loadAd(new AdManagerAdRequest.Builder().build());
                else g.loadAd(new AdRequest.Builder().build());
            }
            view = v;
            viewNet = net;
        }

        void destroyView() {
            if (view == null) return;
            View v = view;
            view = null;
            viewNet = null;
            try {
                if (v instanceof MaxAdView) ((MaxAdView) v).destroy();
                else if (v instanceof LevelPlayBannerAdView) ((LevelPlayBannerAdView) v).destroy();
                else if (v instanceof BaseAdView) ((BaseAdView) v).destroy();
                ViewGroup p = (ViewGroup) v.getParent();
                if (p != null) p.removeView(v);
            } catch (Throwable t) {
                Log.w(TAG, "banner destroy", t);
            }
            if (box != null && !want) box.setVisibility(View.GONE);
        }
    }

    /** Used by the bridge for the game's settings. */
    static String debugJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("rewarded", new org.json.JSONArray(chain(RV)));
            o.put("interstitial", new org.json.JSONArray(chain(IN)));
            o.put("banner", new org.json.JSONArray(chain(BN)));
        } catch (Exception ignored) {}
        return o.toString();
    }
}
