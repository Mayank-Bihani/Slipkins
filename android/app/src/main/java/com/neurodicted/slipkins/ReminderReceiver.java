package com.neurodicted.slipkins;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The daily alarm fires here (not exported: only this app's own alarm can reach it). */
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (Reminder.ACTION.equals(i.getAction())) Reminder.post(c, false);
    }
}
