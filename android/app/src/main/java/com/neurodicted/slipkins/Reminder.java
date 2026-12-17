package com.neurodicted.slipkins;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * The Daily Glide reminder: one notification around 7 PM local time, only on days the player has not
 * played the Daily Glide yet, and only after they said yes in the game. Each day gets a one-shot alarm
 * with a 30-minute window from 7 PM (no exact-alarm permission needed), set again when it fires. v3.14 used
 * an inexact repeating alarm, which Android may hold back by up to 18 hours; a reminder that still arrives
 * after 10 PM is now dropped rather than shown late at night or the next day.
 */
final class Reminder {
    static final String TAG = "SlipkinsReminder";
    static final String ACTION = "com.neurodicted.slipkins.REMIND";
    private static final String PREFS = "slipkins";
    private static final int HOUR = 19;
    private static final int LAST_HOUR = 22;
    private static final long WINDOW = 30 * 60 * 1000L;

    private Reminder() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    static boolean isOn(Context c) { return prefs(c).getBoolean("remind_on", false); }

    static void setOn(Context c, boolean on) {
        prefs(c).edit().putBoolean("remind_on", on).apply();
        if (on) schedule(c); else cancel(c);
    }

    /** The game tells us the day it was last played (yyyy-MM-dd, local) and the streak. */
    static void saveDaily(Context c, String last, int streak) {
        prefs(c).edit().putString("daily_last", last == null ? "" : last).putInt("daily_streak", streak).apply();
    }

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class).setAction(ACTION);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void schedule(Context c) {
        Calendar next = Calendar.getInstance();
        next.set(Calendar.HOUR_OF_DAY, HOUR); next.set(Calendar.MINUTE, 0); next.set(Calendar.SECOND, 0); next.set(Calendar.MILLISECOND, 0);
        if (next.getTimeInMillis() <= System.currentTimeMillis()) next.add(Calendar.DAY_OF_YEAR, 1);
        AlarmManager am = c.getSystemService(AlarmManager.class);
        am.setWindow(AlarmManager.RTC_WAKEUP, next.getTimeInMillis(), WINDOW, alarmIntent(c));
        Log.d(TAG, "daily reminder set for " + next.getTime() + " (30 min window)");
    }

    static void cancel(Context c) {
        c.getSystemService(AlarmManager.class).cancel(alarmIntent(c));
        Log.d(TAG, "daily reminder off");
    }

    static String day(int offset) {
        Calendar d = Calendar.getInstance(); d.add(Calendar.DAY_OF_YEAR, offset);
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d.getTime());
    }

    /** Posts the reminder unless the player turned it off, notifications are blocked, or today's puzzle is done. */
    static boolean post(Context c, boolean evenIfPlayed) {
        SharedPreferences p = prefs(c);
        if (!isOn(c)) { Log.d(TAG, "reminder skipped: off"); return false; }
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (!evenIfPlayed && (hour < HOUR || hour >= LAST_HOUR)) { Log.d(TAG, "reminder skipped: alarm came outside 7-10 PM"); return false; }
        String last = p.getString("daily_last", "");
        if (!evenIfPlayed && day(0).equals(last)) { Log.d(TAG, "reminder skipped: Daily Glide already played today"); return false; }
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!nm.areNotificationsEnabled()) { Log.d(TAG, "reminder skipped: notifications blocked"); return false; }
        int streak = p.getInt("daily_streak", 0);
        boolean alive = streak >= 2 && day(-1).equals(last);
        String title = alive ? "Keep your " + streak + "-day streak going" : "Today's Daily Glide is ready";
        String text = alive ? "Today's Daily Glide is waiting on the ice." : "A fresh frozen lake to solve. Can you match par?";
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("from", "reminder");
        PendingIntent pi = PendingIntent.getActivity(c, 3, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, SlipkinsApp.CH_DAILY)
                .setSmallIcon(R.drawable.ic_stat_slipkins)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setWhen(new Date().getTime())
                .build();
        nm.notify(1, n);
        Events.log(c, "reminder_sent", Events.of("streak", alive ? streak : 0));
        Log.d(TAG, "reminder posted: " + title);
        return true;
    }
}
