package com.neurodicted.slipkins;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import com.google.firebase.analytics.FirebaseAnalytics;
import com.google.firebase.crashlytics.FirebaseCrashlytics;

import org.json.JSONObject;

import java.util.Iterator;

/** Sends game events to Firebase Analytics, leaves a breadcrumb for crash reports and writes a debug log line. */
final class Events {
    static final String TAG = "SlipkinsEvent";

    private Events() {}

    static void log(Context c, String name, Bundle b) {
        try {
            FirebaseAnalytics.getInstance(c).logEvent(name, b);
            FirebaseCrashlytics.getInstance().log(name);
        } catch (Exception e) {
            Log.w(TAG, "event not sent: " + name, e);
        }
        Log.d(TAG, name + " " + describe(b));
    }

    /** Events from the game page arrive as a name and a JSON object of numbers and short strings. */
    static void logJson(Context c, String name, String json) {
        Bundle b = new Bundle();
        try {
            JSONObject o = new JSONObject(json == null || json.isEmpty() ? "{}" : json);
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = o.get(k);
                if (v instanceof Integer || v instanceof Long) b.putLong(k, ((Number) v).longValue());
                else if (v instanceof Number) b.putDouble(k, ((Number) v).doubleValue());
                else if (v instanceof Boolean) b.putLong(k, ((Boolean) v) ? 1 : 0);
                else {
                    String s = String.valueOf(v);
                    b.putString(k, s.length() > 100 ? s.substring(0, 100) : s);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "bad event params for " + name + ": " + json);
        }
        log(c, name, b);
    }

    static Bundle of(Object... kv) {
        Bundle b = new Bundle();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            Object v = kv[i + 1];
            if (v instanceof Number) b.putLong((String) kv[i], ((Number) v).longValue());
            else b.putString((String) kv[i], String.valueOf(v));
        }
        return b;
    }

    private static String describe(Bundle b) {
        StringBuilder s = new StringBuilder("{");
        for (String k : b.keySet()) {
            if (s.length() > 1) s.append(", ");
            s.append(k).append('=').append(b.get(k));
        }
        return s.append('}').toString();
    }
}
