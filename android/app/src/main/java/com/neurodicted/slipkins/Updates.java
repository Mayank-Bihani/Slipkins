package com.neurodicted.slipkins;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.Log;

import com.google.android.play.core.appupdate.AppUpdateInfo;
import com.google.android.play.core.appupdate.AppUpdateManager;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.appupdate.AppUpdateOptions;
import com.google.android.play.core.install.InstallStateUpdatedListener;
import com.google.android.play.core.install.model.AppUpdateType;
import com.google.android.play.core.install.model.InstallStatus;
import com.google.android.play.core.install.model.UpdateAvailability;

/**
 * Google Play in-app updates, steered by Remote Config.
 *
 * Forced: when this build's versionCode is below update_min_version_code (0 = off), Play's
 * full-screen update runs and play waits until it is done. If the player backs out, it comes back
 * the next time the app is opened or resumed.
 *
 * Soft: when update_prompt_enabled is on and Play has a newer build, Play's own "update available"
 * screen shows, at most once every update_prompt_gap_hours. The player can skip it. The download runs
 * in the background, then a small "Restart to update" question asks to finish it.
 *
 * Works only for a build installed from Google Play (internal testing or internal app sharing count).
 * A sideloaded debug APK gets an "app not owned" error, which is logged and ignored.
 */
final class Updates {
    static final int REQUEST_CODE = 4713;
    private static final String TAG = "SlipkinsUpdates";
    private static final String PREFS = "slipkins_updates";

    private final Activity activity;
    private final AppUpdateManager manager;
    private boolean forced, askedRestart, listening;

    private final InstallStateUpdatedListener listener = state -> {
        if (state.installStatus() == InstallStatus.DOWNLOADED) {
            log("update_downloaded", "flexible", "");
            askRestart();
        }
    };

    Updates(Activity a) {
        activity = a;
        manager = AppUpdateManagerFactory.create(a);
    }

    /** Called once Remote Config is active. */
    void check() {
        if (!Rc.bool("update_prompt_enabled") && minVersion() <= 0) return;
        manager.getAppUpdateInfo()
            .addOnSuccessListener(this::decide)
            .addOnFailureListener(e -> Log.i(TAG, "No update info (normal for a sideloaded build): " + e));
    }

    /** Called from onResume: picks up a forced update the player left, and a finished download. */
    void onResume() {
        manager.getAppUpdateInfo().addOnSuccessListener(info -> {
            if (info.installStatus() == InstallStatus.DOWNLOADED) { askRestart(); return; }
            if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                start(info, AppUpdateType.IMMEDIATE);
            } else if (forced && info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                    && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                start(info, AppUpdateType.IMMEDIATE); // the player backed out of a required update
            }
        });
    }

    /** Result of Play's update screen, passed on from MainActivity.onActivityResult. */
    void onResult(int resultCode) {
        String type = forced ? "immediate" : "flexible";
        String result = resultCode == Activity.RESULT_OK ? "accepted"
            : resultCode == Activity.RESULT_CANCELED ? "declined" : "failed";
        log("update_result", type, result);
    }

    void destroy() {
        if (listening) { manager.unregisterListener(listener); listening = false; }
    }

    private void decide(AppUpdateInfo info) {
        if (info.installStatus() == InstallStatus.DOWNLOADED) { askRestart(); return; }
        if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) return;
        long min = minVersion();
        if (min > 0 && BuildConfig.VERSION_CODE < min && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
            forced = true;
            start(info, AppUpdateType.IMMEDIATE);
            return;
        }
        if (!Rc.bool("update_prompt_enabled") || !info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) return;
        SharedPreferences p = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long gap = Math.max(0, Rc.num("update_prompt_gap_hours")) * 3600_000L;
        long now = System.currentTimeMillis();
        if (now - p.getLong("last_prompt", 0) < gap) return;
        p.edit().putLong("last_prompt", now).apply();
        if (!listening) { manager.registerListener(listener); listening = true; }
        start(info, AppUpdateType.FLEXIBLE);
    }

    private void start(AppUpdateInfo info, int type) {
        if (activity.isFinishing()) return;
        try {
            boolean shown = manager.startUpdateFlowForResult(info, activity,
                AppUpdateOptions.newBuilder(type).build(), REQUEST_CODE);
            if (shown) log("update_prompt_shown", type == AppUpdateType.IMMEDIATE ? "immediate" : "flexible", "");
        } catch (Exception e) {
            Log.w(TAG, "Could not start the update screen", e);
        }
    }

    private void askRestart() {
        if (askedRestart || activity.isFinishing()) return;
        askedRestart = true;
        new AlertDialog.Builder(activity)
            .setTitle("Update ready")
            .setMessage("A new version of Slipkins is downloaded. Restart now to finish? Your progress is kept.")
            .setPositiveButton("Restart", (d, w) -> { log("update_restart", "flexible", "now"); manager.completeUpdate(); })
            .setNegativeButton("Later", (d, w) -> { log("update_restart", "flexible", "later"); askedRestart = false; })
            .setCancelable(true)
            .show();
    }

    private static long minVersion() { return Rc.num("update_min_version_code"); }

    private void log(String name, String type, String result) {
        Bundle b = new Bundle();
        b.putString("update_type", type);
        if (!result.isEmpty()) b.putString("result", result);
        b.putLong("version_code", BuildConfig.VERSION_CODE);
        Events.log(activity, name, b);
    }
}
