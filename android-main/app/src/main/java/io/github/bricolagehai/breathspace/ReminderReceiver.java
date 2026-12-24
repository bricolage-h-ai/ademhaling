package io.github.bricolagehai.breathspace;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

/**
 * V74 · slim daily reminders (morning, afternoon, before sleep).
 * The page sends the list via BreathspaceNative.setReminders; it is kept in SharedPreferences.
 * Each moment gets one alarm; when it fires we show the notification and set the next one (tomorrow).
 * V86: the alarm goes off on the minute when Android allows exact alarms ("Alarms & reminders"),
 * otherwise the inexact alarm stays as a fallback. RescheduleReceiver sets the alarms again after
 * a restart, an app update and a time or time-zone change, so the app does not need to be opened.
 * Id "t" is a one-off test notification one minute later (Settings → Notifications).
 * V89: reminders are always silent, only visual: their own channel without sound or vibration
 * (an app cannot make an existing channel quieter, so "rhythm" is replaced by "rhythm_quiet";
 * a channel the user had switched off stays off).
 */
public class ReminderReceiver extends BroadcastReceiver {

    static final String PREFS = "reminders";
    static final String CHANNEL = "rhythm_quiet"; // V89: silent channel (no sound, no vibration), replaces "rhythm"
    static final String OLD_CHANNEL = "rhythm";
    static final String[] IDS = {"m", "a", "e"};

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String id = intent.getStringExtra("id");
        if ("t".equals(id)) {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            show(ctx, "t", p.getString("testTitle", "Breathspace"), p.getString("testText", ""));
            return;
        }
        JSONObject r = find(ctx, id);
        if (r == null) return;
        show(ctx, id, r.optString("title", "Breathspace"), r.optString("text", ""));
        schedule(ctx, id, r.optString("t", "08:00"), true);
    }

    static void save(Context ctx, String json) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("list", json).apply();
    }

    static JSONObject find(Context ctx, String id) {
        try {
            JSONArray a = new JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (o.optString("id").equals(id)) return o;
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Cancel all three alarms, then set one for every moment in the saved list. */
    static void scheduleAll(Context ctx) {
        NotificationManager nm0 = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm0 != null) ensureChannel(nm0);
        for (String id : IDS) cancel(ctx, id);
        for (String id : IDS) {
            JSONObject o = find(ctx, id);
            if (o != null) schedule(ctx, id, o.optString("t", "08:00"), false);
        }
    }

    private static PendingIntent alarmIntent(Context ctx, String id) {
        Intent i = new Intent(ctx, ReminderReceiver.class).putExtra("id", id);
        return PendingIntent.getBroadcast(ctx, 100 + idx(id), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static int idx(String id) { return "m".equals(id) ? 0 : "a".equals(id) ? 1 : "t".equals(id) ? 3 : 2; }

    /** V86: notifications can actually show (permission, app switch and our channel). */
    static boolean notificationsAllowed(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || !nm.areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = nm.getNotificationChannel(CHANNEL);
            if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        }
        return true;
    }

    /** V86: exact alarms allowed (always below Android 12; from 12 the "Alarms & reminders" access). */
    static boolean exactAllowed(Context ctx) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    /** V86: on the minute when allowed, else the inexact alarm (may arrive a few minutes late). */
    private static void setAlarm(Context ctx, long at, PendingIntent pi) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try {
            if (exactAllowed(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    /** V86: one test notification one minute from now; returns the time it is due (ms). */
    static long scheduleTest(Context ctx, String title, String text) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("testTitle", title == null || title.isEmpty() ? "Breathspace" : title)
                .putString("testText", text == null ? "" : text).apply();
        long at = System.currentTimeMillis() + 60000;
        setAlarm(ctx, at, alarmIntent(ctx, "t"));
        return at;
    }

    static void cancel(Context ctx, String id) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(alarmIntent(ctx, id));
    }

    static void schedule(Context ctx, String id, String hhmm, boolean tomorrow) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        int h = 8, m = 0;
        try { String[] p = hhmm.split(":"); h = Integer.parseInt(p[0]); m = Integer.parseInt(p[1]); } catch (Exception ignored) { }
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, m); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        if (tomorrow || c.getTimeInMillis() <= System.currentTimeMillis() + 5000) c.add(Calendar.DAY_OF_YEAR, 1);
        setAlarm(ctx, c.getTimeInMillis(), alarmIntent(ctx, id));
    }

    /** V89: the silent channel (shown in the status bar and the shade, no sound, no vibration); the old channel goes. */
    static void ensureChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT < 26) return;
        int imp = NotificationManager.IMPORTANCE_DEFAULT;
        NotificationChannel old = nm.getNotificationChannel(OLD_CHANNEL);
        if (old != null) {
            if (old.getImportance() == NotificationManager.IMPORTANCE_NONE) imp = NotificationManager.IMPORTANCE_NONE;
            try { nm.deleteNotificationChannel(OLD_CHANNEL); } catch (Exception ignored) { }
        }
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Daily rhythm", imp);
            ch.setDescription("Silent reminders for your breathing moments: no sound, no vibration");
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.enableLights(false);
            nm.createNotificationChannel(ch);
        }
    }

    static void show(Context ctx, String id, String title, String text) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        ensureChannel(nm);
        Intent open = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (!"t".equals(id)) open.putExtra("moment", id);
        PendingIntent pi = PendingIntent.getActivity(ctx, 200 + idx(id), open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, CHANNEL) : new Notification.Builder(ctx);
        b.setSmallIcon(R.drawable.ic_stat_breath)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setColor(0xFFD8BE8E)
                .setCategory(Notification.CATEGORY_REMINDER);
        if (Build.VERSION.SDK_INT < 26) { b.setDefaults(0); b.setSound(null); b.setVibrate(null); } // V89: silent on old Android too
        nm.notify(300 + idx(id), b.build());
    }
}
