package io.github.bricolagehai.breathspace;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * V86 · puts the daily reminders back without opening the app:
 * after a phone restart, an app update, a time or time-zone change,
 * and when the "Alarms & reminders" access changes (then they go off on the minute).
 */
public class RescheduleReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        ReminderReceiver.scheduleAll(ctx);
    }
}
