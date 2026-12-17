package com.neurodicted.slipkins;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.util.Log;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

/**
 * Push messages from Firebase Cloud Messaging. While the game is closed, Android shows a push itself
 * on the "news" channel. While it is open, this shows it, so a push is never lost.
 */
public class PushService extends FirebaseMessagingService {
    static final String TAG = "SlipkinsPush";

    @Override
    public void onNewToken(String token) {
        Log.d(TAG, "new FCM token" + (BuildConfig.DEBUG ? ": " + token : ""));
    }

    @Override
    public void onMessageReceived(RemoteMessage msg) {
        RemoteMessage.Notification n = msg.getNotification();
        Log.d(TAG, "push received" + (n != null ? ": " + n.getTitle() : " (data only)"));
        if (n == null) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (!nm.areNotificationsEnabled()) return;
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification note = new Notification.Builder(this, SlipkinsApp.CH_NEWS)
                .setSmallIcon(R.drawable.ic_stat_slipkins)
                .setContentTitle(n.getTitle() != null ? n.getTitle() : getString(R.string.app_name))
                .setContentText(n.getBody())
                .setStyle(new Notification.BigTextStyle().bigText(n.getBody()))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(100 + (int) (System.currentTimeMillis() % 1000), note);
    }
}
