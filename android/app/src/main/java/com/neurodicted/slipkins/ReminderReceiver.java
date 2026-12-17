package com.neurodicted.slipkins;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The daily alarm fires here (not exported: only this app's own alarm can reach it). */
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!Reminder.ACTION.equals(i.getAction())) return;
        Reminder.post(c, false);
        // One-shot alarm: set tomorrow's (schedule() always picks the next 7 PM still ahead).
        if (Reminder.isOn(c)) Reminder.schedule(c);
    }
}
