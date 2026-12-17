package com.neurodicted.slipkins;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.util.Log;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.remoteconfig.FirebaseRemoteConfig;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings;

/**
 * Starts the app-wide services: notification channels, the ads SDK, Remote Config and the push token.
 * Firebase itself (Analytics, Crashlytics) starts on its own from google-services.json.
 */
public class SlipkinsApp extends Application {

    static final String CH_DAILY = "daily";
    static final String CH_NEWS = "news";
    private static final String TAG = "SlipkinsApp";

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels();
        Ads.init(this);
        startRemoteConfig();
        logPushToken();
        if (Reminder.isOn(this)) Reminder.schedule(this);
    }

    private void createChannels() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel daily = new NotificationChannel(CH_DAILY, getString(R.string.channel_daily), NotificationManager.IMPORTANCE_DEFAULT);
        daily.setDescription(getString(R.string.channel_daily_desc));
        NotificationChannel news = new NotificationChannel(CH_NEWS, getString(R.string.channel_news), NotificationManager.IMPORTANCE_DEFAULT);
        news.setDescription(getString(R.string.channel_news_desc));
        nm.createNotificationChannel(daily);
        nm.createNotificationChannel(news);
    }

    /** Ready for tuning values from the Firebase console later; the game does not read any yet. */
    private void startRemoteConfig() {
        try {
            FirebaseRemoteConfig rc = FirebaseRemoteConfig.getInstance();
            rc.setConfigSettingsAsync(new FirebaseRemoteConfigSettings.Builder()
                    .setMinimumFetchIntervalInSeconds(BuildConfig.DEBUG ? 60 : 3600).build());
            rc.fetchAndActivate().addOnCompleteListener(t ->
                    Log.d(TAG, "remote config " + (t.isSuccessful() ? "fetched, " + rc.getAll().size() + " values" : "not fetched: " + t.getException())));
        } catch (Exception e) {
            Log.w(TAG, "remote config not started", e);
        }
    }

    /** The push token is what the Firebase console needs to send a test message to this phone. */
    private void logPushToken() {
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(t -> {
                if (t.isSuccessful() && t.getResult() != null) {
                    String tok = t.getResult();
                    Log.d(PushService.TAG, "FCM token ready" + (BuildConfig.DEBUG ? ": " + tok : " (" + tok.length() + " chars)"));
                } else {
                    Log.w(PushService.TAG, "FCM token not available: " + t.getException());
                }
            });
        } catch (Exception e) {
            Log.w(PushService.TAG, "FCM not started", e);
        }
    }
}
