package com.neurodicted.slipkins;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import com.google.android.gms.ads.rewarded.RewardedAd;
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback;

/**
 * Real ads in the game's existing ad spots: the banner on the worlds map, the between-level
 * interstitial and the rewarded ads (double coins, free coins, free hint, double daily gift).
 * The game still decides when an ad may show; this only shows it and reports back.
 *
 * The unit ids are Google's sample AdMob units, which always serve test ads and are safe to tap.
 * Swap them (and admob_app_id in strings.xml) for real ones once an ad network is chosen.
 * Every path answers the game exactly once, so a missing or failed ad never leaves it waiting.
 */
final class Ads {
    static final String TAG = "SlipkinsAds";
    private static final String BANNER_ID = "ca-app-pub-3940256099942544/6300978111";
    private static final String INTER_ID = "ca-app-pub-3940256099942544/1033173712";
    private static final String REWARDED_ID = "ca-app-pub-3940256099942544/5224354917";
    /** How long a rewarded ad may still be loading when the player asks for one. */
    private static final long RV_WAIT_MS = 6000;

    interface Answer { void done(int id, boolean shown, boolean earned); }

    private final MainActivity act;
    private final FrameLayout root;
    private final Answer answer;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private InterstitialAd inter;
    private RewardedAd rewarded;
    private boolean interLoading, rvLoading, destroyed;
    private int interFails, rvFails;
    private int pendingRv; private String pendingRvPlace;
    private final Runnable rvTimeout = this::rvTimedOut;

    /** No rewarded ad arrived in time (or it failed to load): tell the game, once. */
    private void rvTimedOut() {
        if (pendingRv == 0) return;
        int id = pendingRv; String place = pendingRvPlace; pendingRv = 0;
        Events.log(act, "ad_unavailable", Events.of("ad_type", "rewarded", "placement", place));
        answer.done(id, false, false);
    }
    private AdView banner;

    static void init(Context c) {
        // Google asks for the SDK to start off the main thread; ads requested before it is ready wait for it.
        new Thread(() -> MobileAds.initialize(c, s -> Log.d(TAG, "ads SDK ready")), "ads-init").start();
    }

    Ads(MainActivity act, FrameLayout root, Answer answer) {
        this.act = act; this.root = root; this.answer = answer;
        loadInter();
        loadRewarded();
    }

    // ---------- between-level interstitial ----------

    private void loadInter() {
        if (destroyed || inter != null || interLoading) return;
        interLoading = true;
        InterstitialAd.load(act, INTER_ID, new AdRequest.Builder().build(), new InterstitialAdLoadCallback() {
            @Override public void onAdLoaded(InterstitialAd ad) {
                interLoading = false; inter = ad; interFails = 0;
                Log.d(TAG, "interstitial loaded");
            }
            @Override public void onAdFailedToLoad(LoadAdError e) {
                interLoading = false; interFails++;
                Log.w(TAG, "interstitial failed to load: " + e.getCode() + " " + e.getMessage());
                Events.log(act, "ad_load_failed", Events.of("ad_type", "interstitial", "code", e.getCode()));
                ui.postDelayed(Ads.this::loadInter, retryMs(interFails));
            }
        });
    }

    // ---------- rewarded ----------

    private void loadRewarded() {
        if (destroyed || rewarded != null || rvLoading) return;
        rvLoading = true;
        RewardedAd.load(act, REWARDED_ID, new AdRequest.Builder().build(), new RewardedAdLoadCallback() {
            @Override public void onAdLoaded(RewardedAd ad) {
                rvLoading = false; rewarded = ad; rvFails = 0;
                Log.d(TAG, "rewarded loaded");
                if (pendingRv != 0) {
                    ui.removeCallbacks(rvTimeout);
                    int id = pendingRv; String place = pendingRvPlace; pendingRv = 0;
                    showRewarded(place, id);
                }
            }
            @Override public void onAdFailedToLoad(LoadAdError e) {
                rvLoading = false; rvFails++;
                Log.w(TAG, "rewarded failed to load: " + e.getCode() + " " + e.getMessage());
                Events.log(act, "ad_load_failed", Events.of("ad_type", "rewarded", "code", e.getCode()));
                if (pendingRv != 0) { ui.removeCallbacks(rvTimeout); rvTimeout.run(); }
                ui.postDelayed(Ads.this::loadRewarded, retryMs(rvFails));
            }
        });
    }

    private static long retryMs(int fails) {
        return Math.min(600_000L, 15_000L << Math.min(fails, 6));
    }

    /** The game asks for an ad. kind is "rewarded" or "interstitial". Runs on the main thread. */
    void show(String kind, String place, int id) {
        if (destroyed) { answer.done(id, false, false); return; }
        if ("rewarded".equals(kind)) {
            if (rewarded != null) { showRewarded(place, id); return; }
            // still loading (or failed earlier): give it a few seconds before saying no
            if (pendingRv != 0) { ui.removeCallbacks(rvTimeout); rvTimeout.run(); }
            pendingRv = id; pendingRvPlace = place;
            ui.postDelayed(rvTimeout, RV_WAIT_MS);
            loadRewarded();
        } else {
            if (inter == null) {
                Events.log(act, "ad_unavailable", Events.of("ad_type", "interstitial", "placement", place));
                answer.done(id, false, false);
                loadInter();
                return;
            }
            InterstitialAd ad = inter; inter = null;
            final boolean[] shown = {false};
            ad.setFullScreenContentCallback(new FullScreenContentCallback() {
                @Override public void onAdShowedFullScreenContent() {
                    shown[0] = true;
                    Events.log(act, "ad_shown", Events.of("ad_type", "interstitial", "placement", place));
                }
                @Override public void onAdDismissedFullScreenContent() { answer.done(id, true, false); loadInter(); }
                @Override public void onAdFailedToShowFullScreenContent(AdError e) {
                    Log.w(TAG, "interstitial failed to show: " + e.getMessage());
                    answer.done(id, shown[0], false); loadInter();
                }
            });
            ad.show(act);
        }
    }

    private void showRewarded(String place, int id) {
        RewardedAd ad = rewarded; rewarded = null;
        final boolean[] shown = {false}, earned = {false};
        ad.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override public void onAdShowedFullScreenContent() {
                shown[0] = true;
                Events.log(act, "ad_shown", Events.of("ad_type", "rewarded", "placement", place));
            }
            @Override public void onAdDismissedFullScreenContent() {
                if (!earned[0]) Events.log(act, "ad_closed_early", Events.of("ad_type", "rewarded", "placement", place));
                answer.done(id, true, earned[0]); loadRewarded();
            }
            @Override public void onAdFailedToShowFullScreenContent(AdError e) {
                Log.w(TAG, "rewarded failed to show: " + e.getMessage());
                answer.done(id, shown[0], earned[0]); loadRewarded();
            }
        });
        ad.show(act, item -> {
            earned[0] = true;
            Events.log(act, "ad_reward", Events.of("ad_type", "rewarded", "placement", place));
        });
    }

    // ---------- banner on the worlds map ----------

    /**
     * Shows the banner over the game's banner strip, or hides it. Position and size come from the page
     * in CSS pixels; pageWidth is the page's width in CSS pixels, to turn them into screen pixels.
     */
    void banner(boolean on, double top, double height, double pageWidth, int webWidthPx) {
        if (destroyed) return;
        if (!on) { if (banner != null) { banner.setVisibility(View.GONE); banner.pause(); } return; }
        if (banner == null) {
            banner = new AdView(act);
            banner.setAdUnitId(BANNER_ID);
            banner.setAdSize(AdSize.BANNER);
            banner.setAdListener(new AdListener() {
                @Override public void onAdLoaded() { Log.d(TAG, "banner loaded"); }
                @Override public void onAdFailedToLoad(LoadAdError e) {
                    Log.w(TAG, "banner failed to load: " + e.getCode() + " " + e.getMessage());
                    Events.log(act, "ad_load_failed", Events.of("ad_type", "banner", "code", e.getCode()));
                }
                @Override public void onAdImpression() { Events.log(act, "ad_shown", Events.of("ad_type", "banner", "placement", "map")); }
            });
            root.addView(banner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
            banner.loadAd(new AdRequest.Builder().build());
        }
        float scale = pageWidth > 0 && webWidthPx > 0 ? (float) (webWidthPx / pageWidth) : act.getResources().getDisplayMetrics().density;
        int adH = AdSize.BANNER.getHeightInPixels(act);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) banner.getLayoutParams();
        lp.topMargin = Math.max(0, Math.round((float) (top * scale) + ((float) (height * scale) - adH) / 2f));
        banner.setLayoutParams(lp);
        banner.setVisibility(View.VISIBLE);
        banner.resume();
    }

    void pause() { if (banner != null) banner.pause(); }
    void resume() { if (banner != null && banner.getVisibility() == View.VISIBLE) banner.resume(); }

    void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        if (pendingRv != 0) { int id = pendingRv; pendingRv = 0; answer.done(id, false, false); }
        if (banner != null) { root.removeView(banner); banner.destroy(); banner = null; }
    }
}
