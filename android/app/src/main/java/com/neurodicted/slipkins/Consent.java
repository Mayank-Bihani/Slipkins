package com.neurodicted.slipkins;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.util.Log;

import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.UserMessagingPlatform;

/**
 * Privacy consent (v3.18) through Google's User Messaging Platform. It shows the GDPR message in the EEA, UK and
 * Switzerland, and the US state message where the Ad Manager network has one switched on; elsewhere it shows nothing.
 * The answer is saved in the standard IAB keys, which Google Ad Manager reads itself. MAX and LevelPlay get it from {@link Ads}.
 * The forms are made in Ad Manager > Privacy & messaging; until then UMP shows nothing and ads load without a form.
 */
final class Consent {
    private static final String TAG = "SlipkinsConsent";
    private static boolean asked;

    private Consent() {}

    /** Asks once per launch; {@code done} runs once, on the main thread, whatever happens. */
    static void gather(Activity a, Runnable done) {
        if (asked) { done.run(); return; }
        asked = true;
        final boolean[] fired = {false};
        Runnable once = () -> { if (!fired[0]) { fired[0] = true; done.run(); } };
        try {
            ConsentInformation ci = UserMessagingPlatform.getConsentInformation(a);
            ConsentRequestParameters params = new ConsentRequestParameters.Builder()
                    .setTagForUnderAgeOfConsent(false).build();
            ci.requestConsentInfoUpdate(a, params,
                    () -> UserMessagingPlatform.loadAndShowConsentFormIfRequired(a, err -> {
                        if (err != null) Log.w(TAG, "consent form: " + err.getErrorCode() + " " + err.getMessage());
                        report(a, ci, err == null ? "" : "form_" + err.getErrorCode());
                        a.runOnUiThread(once);
                    }),
                    err -> {
                        Log.w(TAG, "consent info: " + err.getErrorCode() + " " + err.getMessage());
                        report(a, ci, "info_" + err.getErrorCode());
                        a.runOnUiThread(once);
                    });
            // Consent saved on an earlier launch still counts, so ads can start loading while the update runs.
            if (ci.canRequestAds()) once.run();
        } catch (Exception e) {
            Log.w(TAG, "consent not asked", e);
            once.run();
        }
    }

    static boolean canRequestAds(Context c) {
        try { return UserMessagingPlatform.getConsentInformation(c).canRequestAds(); } catch (Exception e) { return true; }
    }

    /** True where the law asks for a way to change the answer later (the game shows "Privacy choices" then). */
    static boolean optionsRequired(Context c) {
        try {
            return UserMessagingPlatform.getConsentInformation(c).getPrivacyOptionsRequirementStatus()
                    == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED;
        } catch (Exception e) {
            return false;
        }
    }

    static void showOptions(Activity a, Runnable after) {
        try {
            UserMessagingPlatform.showPrivacyOptionsForm(a, err -> {
                if (err != null) Log.w(TAG, "privacy options: " + err.getMessage());
                report(a, UserMessagingPlatform.getConsentInformation(a), err == null ? "changed" : "options_" + err.getErrorCode());
                a.runOnUiThread(after);
            });
        } catch (Exception e) {
            Log.w(TAG, "privacy options not shown", e);
        }
    }

    /** True when the GDPR applies to this player (the saved IAB answer says so). */
    static boolean gdprApplies(Context c) {
        return prefs(c).getInt("IABTCF_gdprApplies", 0) == 1;
    }

    /** Under the GDPR: did the player agree to storing and reading data on the device (purpose 1)? */
    static boolean gdprStorageConsent(Context c) {
        String p = prefs(c).getString("IABTCF_PurposeConsents", "");
        return p != null && p.length() > 0 && p.charAt(0) == '1';
    }

    /** US state privacy: did the player opt out of sale or sharing? (IAB US privacy string, third letter Y) */
    static boolean usOptOut(Context c) {
        String u = prefs(c).getString("IABUSPrivacy_String", "");
        return u != null && u.length() >= 3 && u.charAt(2) == 'Y';
    }

    @SuppressWarnings("deprecation")
    private static SharedPreferences prefs(Context c) {
        return PreferenceManager.getDefaultSharedPreferences(c);
    }

    private static void report(Context c, ConsentInformation ci, String error) {
        String status;
        switch (ci.getConsentStatus()) {
            case ConsentInformation.ConsentStatus.OBTAINED: status = "obtained"; break;
            case ConsentInformation.ConsentStatus.NOT_REQUIRED: status = "not_required"; break;
            case ConsentInformation.ConsentStatus.REQUIRED: status = "required"; break;
            default: status = "unknown";
        }
        Events.log(c, "consent_result", Events.of("status", status, "can_request_ads", ci.canRequestAds() ? 1 : 0,
                "gdpr", gdprApplies(c) ? 1 : 0, "storage_consent", gdprStorageConsent(c) ? 1 : 0,
                "us_opt_out", usOptOut(c) ? 1 : 0, "error", error));
    }
}
