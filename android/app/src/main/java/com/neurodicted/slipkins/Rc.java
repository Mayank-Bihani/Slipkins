package com.neurodicted.slipkins;

import android.util.Log;

import com.google.firebase.remoteconfig.FirebaseRemoteConfig;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigValue;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Remote Config keys for ads and purchases (v3.18), with safe defaults that work with no network at all.
 * At launch the values fetched last time are switched on, then a fresh fetch is saved for the next launch,
 * so a change made in the Firebase console takes effect the next time the game starts.
 */
final class Rc {
    private static final String TAG = "SlipkinsRc";

    static final Map<String, Object> DEFAULTS = new HashMap<>();
    static {
        // kill switches
        DEFAULTS.put("ads_enabled", true);
        DEFAULTS.put("ads_rewarded_enabled", true);
        DEFAULTS.put("ads_interstitial_enabled", false);
        DEFAULTS.put("ads_banner_enabled", false);
        // mediation order per format, first to last; networks: max, levelplay, gam (Google Ad Manager)
        DEFAULTS.put("ads_chain_rewarded", "max,levelplay,gam");
        DEFAULTS.put("ads_chain_interstitial", "max,levelplay,gam");
        DEFAULTS.put("ads_chain_banner", "max,levelplay,gam");
        DEFAULTS.put("ads_disabled_networks", "");
        DEFAULTS.put("ads_timeout_fullscreen_sec", 10L);
        DEFAULTS.put("ads_timeout_banner_sec", 6L);
        // interstitial pacing
        DEFAULTS.put("inter_min_levels_cleared", 8L);
        DEFAULTS.put("inter_gap_levels", 3L);
        DEFAULTS.put("inter_gap_sec", 180L);
        DEFAULTS.put("inter_after_rewarded_sec", 90L);
        DEFAULTS.put("inter_daily_cap", 8L);
        DEFAULTS.put("inter_skip_after_fails", 3L);
        DEFAULTS.put("inter_quiet_after_purchase_hours", 24L);
        DEFAULTS.put("banner_min_levels_cleared", 8L);
        // rewarded payouts and caps
        DEFAULTS.put("rv_hint_daily_cap", 3L);
        DEFAULTS.put("rv_coins_daily_cap", 5L);
        DEFAULTS.put("rv_coins_amount", 40L);
        DEFAULTS.put("rv_double_win_min_coins", 10L);
        DEFAULTS.put("rv_gift_double_enabled", true);
        // test devices: advertising IDs for MAX and LevelPlay, Google's hashed device IDs for Ad Manager (comma separated)
        DEFAULTS.put("ads_test_devices", "");
        DEFAULTS.put("ads_test_devices_gam", "");
        // purchases
        DEFAULTS.put("iap_enabled", true);
        DEFAULTS.put("iap_starter_offer_enabled", true);

        DEFAULTS.put("update_prompt_enabled", true);
        DEFAULTS.put("update_prompt_gap_hours", 24L);
        DEFAULTS.put("update_min_version_code", 0L);
    }

    private static boolean ready;
    private static final List<Runnable> waiting = new ArrayList<>();
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    private Rc() {}

    /** Runs on the main thread once last launch's values are switched on, or after 2 seconds at most. */
    static void whenReady(Runnable r) {
        synchronized (waiting) {
            if (!ready) {
                waiting.add(r);
                main.postDelayed(Rc::markReady, 2000);
                return;
            }
        }
        main.post(r);
    }

    private static void markReady() {
        List<Runnable> run;
        synchronized (waiting) {
            if (ready) return;
            ready = true;
            run = new ArrayList<>(waiting);
            waiting.clear();
        }
        for (Runnable r : run) main.post(r);
    }

    static void start() {
        try {
            FirebaseRemoteConfig rc = FirebaseRemoteConfig.getInstance();
            rc.setConfigSettingsAsync(new FirebaseRemoteConfigSettings.Builder()
                    .setMinimumFetchIntervalInSeconds(BuildConfig.DEBUG ? 60 : 3600).build());
            rc.setDefaultsAsync(DEFAULTS);
            rc.activate().addOnCompleteListener(a -> {
                Log.d(TAG, "values from last fetch " + (a.isSuccessful() && Boolean.TRUE.equals(a.getResult()) ? "switched on" : "unchanged"));
                markReady();
                rc.fetch().addOnCompleteListener(f ->
                        Log.d(TAG, f.isSuccessful() ? "fetched, used from next launch" : "not fetched: " + f.getException()));
            });
        } catch (Exception e) {
            Log.w(TAG, "remote config not started", e);
            markReady();
        }
    }

    private static FirebaseRemoteConfigValue value(String key) {
        try {
            FirebaseRemoteConfigValue v = FirebaseRemoteConfig.getInstance().getValue(key);
            return v.getSource() == FirebaseRemoteConfig.VALUE_SOURCE_STATIC ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean bool(String key) {
        FirebaseRemoteConfigValue v = value(key);
        if (v != null) try { return v.asBoolean(); } catch (Exception ignored) {}
        Object d = DEFAULTS.get(key);
        return d instanceof Boolean && (Boolean) d;
    }

    static long num(String key) {
        FirebaseRemoteConfigValue v = value(key);
        if (v != null) try { return v.asLong(); } catch (Exception ignored) {}
        Object d = DEFAULTS.get(key);
        return d instanceof Number ? ((Number) d).longValue() : 0;
    }

    static String str(String key) {
        FirebaseRemoteConfigValue v = value(key);
        if (v != null) return v.asString();
        Object d = DEFAULTS.get(key);
        return d == null ? "" : String.valueOf(d);
    }

    static List<String> list(String key) {
        List<String> out = new ArrayList<>();
        for (String s : str(key).split(",")) {
            String t = s.trim().toLowerCase();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    /** What the game page needs to know: switches, pacing and payouts, all read once at launch. */
    static String gameConfigJson() {
        JSONObject o = new JSONObject();
        try {
            boolean ads = bool("ads_enabled");
            o.put("rewarded", ads && bool("ads_rewarded_enabled"));
            o.put("interstitial", ads && bool("ads_interstitial_enabled"));
            o.put("banner", ads && bool("ads_banner_enabled"));
            o.put("interMinCleared", num("inter_min_levels_cleared"));
            o.put("interGapLevels", num("inter_gap_levels"));
            o.put("interGapSec", num("inter_gap_sec"));
            o.put("interAfterRvSec", num("inter_after_rewarded_sec"));
            o.put("interDailyCap", num("inter_daily_cap"));
            o.put("interSkipAfterFails", num("inter_skip_after_fails"));
            o.put("interQuietAfterPurchaseHours", num("inter_quiet_after_purchase_hours"));
            o.put("bannerMinCleared", num("banner_min_levels_cleared"));
            o.put("rvHintCap", num("rv_hint_daily_cap"));
            o.put("rvCoinsCap", num("rv_coins_daily_cap"));
            o.put("rvCoins", num("rv_coins_amount"));
            o.put("rvDoubleWinMinCoins", num("rv_double_win_min_coins"));
            o.put("rvGiftDouble", bool("rv_gift_double_enabled"));
            o.put("iap", bool("iap_enabled"));
            o.put("starterOffer", bool("iap_starter_offer_enabled"));
        } catch (Exception e) {
            Log.w(TAG, "game config", e);
        }
        return o.toString();
    }
}
