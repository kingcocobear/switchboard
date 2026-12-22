package org.switchboard.launcher;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Calendar;

/** Keeps the daily wake-up call scheduled, and starts the ringing when its time comes. */
public class WakeUp extends BroadcastReceiver {
    static final String RING = "org.switchboard.launcher.RING";
    private static final long SNOOZE_MS = 5 * 60 * 1000;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("wake", Context.MODE_PRIVATE);
    }

    static boolean allowed(Context c) {
        return Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    static void set(Context c, int hour, int minute) {
        prefs(c).edit().putInt("at", hour * 60 + minute).remove("snooze").commit();
        schedule(c);
    }

    static void clear(Context c) {
        prefs(c).edit().clear().commit();
        c.getSystemService(AlarmManager.class).cancel(ringIntent(c));
    }

    static void snooze(Context c) {
        prefs(c).edit().putLong("snooze", System.currentTimeMillis() + SNOOZE_MS).commit();
        schedule(c);
    }

    /** One alarm is pending at a time: a snooze if there is one, otherwise the next daily time. */
    static void schedule(Context c) {
        SharedPreferences p = prefs(c);
        int at = p.getInt("at", -1);
        long snooze = p.getLong("snooze", 0), now = System.currentTimeMillis(), when;
        if (snooze > now) {
            when = snooze;
        } else if (at >= 0) {
            Calendar d = Calendar.getInstance();
            d.set(Calendar.HOUR_OF_DAY, at / 60);
            d.set(Calendar.MINUTE, at % 60);
            d.set(Calendar.SECOND, 0);
            d.set(Calendar.MILLISECOND, 0);
            if (d.getTimeInMillis() <= now) d.add(Calendar.DAY_OF_YEAR, 1);
            when = d.getTimeInMillis();
        } else {
            return;
        }
        if (!allowed(c)) return;
        PendingIntent show = PendingIntent.getActivity(c, 1, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        c.getSystemService(AlarmManager.class)
                .setAlarmClock(new AlarmManager.AlarmClockInfo(when, show), ringIntent(c));
    }

    private static PendingIntent ringIntent(Context c) {
        return PendingIntent.getBroadcast(c, 2, new Intent(c, WakeUp.class).setAction(RING),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        if (RING.equals(i.getAction())) {
            prefs(c).edit().remove("snooze").commit();
            c.startForegroundService(new Intent(c, RingService.class));
        }
        schedule(c); // the next day; also after a restart, an update or a clock change
    }
}
