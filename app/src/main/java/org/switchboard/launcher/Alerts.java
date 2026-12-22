package org.switchboard.launcher;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Shows the event alerts the page has planned, even when Switchboard is closed. */
public class Alerts extends BroadcastReceiver {
    static final String NEWS = "org.switchboard.launcher.NEWS";
    private static final String DUE = "org.switchboard.launcher.ALERT";
    private static final long LATE_MS = 5 * 60 * 60 * 1000; // older ones are no use any more

    /** Replaces the whole plan: a list of {at, title, text}. */
    static void plan(Context c, String json) {
        prefs(c).edit().putString("plan", json).commit();
        next(c);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("alerts", Context.MODE_PRIVATE);
    }

    private static JSONArray read(Context c) {
        try {
            return new JSONArray(prefs(c).getString("plan", "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    private static PendingIntent due(Context c) {
        return PendingIntent.getBroadcast(c, 6, new Intent(c, Alerts.class).setAction(DUE),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void next(Context c) {
        long first = Long.MAX_VALUE, now = System.currentTimeMillis();
        JSONArray all = read(c);
        for (int i = 0; i < all.length(); i++) {
            long at = all.optJSONObject(i) == null ? 0 : all.optJSONObject(i).optLong("at");
            if (at > now && at < first) first = at;
        }
        AlarmManager am = c.getSystemService(AlarmManager.class);
        am.cancel(due(c));
        if (first < Long.MAX_VALUE) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, first, due(c));
    }

    @Override
    public void onReceive(Context c, Intent i) {
        long now = System.currentTimeMillis(), done = prefs(c).getLong("done", 0), last = done;
        JSONArray all = read(c);
        for (int n = 0; n < all.length(); n++) {
            JSONObject a = all.optJSONObject(n);
            if (a == null) continue;
            long at = a.optLong("at");
            if (at > now || at <= done || at < now - LATE_MS) continue;
            show(c, a);
            last = Math.max(last, at);
        }
        if (last > done) prefs(c).edit().putLong("done", last).commit();
        next(c); // also after a restart, an update or a clock change
    }

    private static void show(Context c, JSONObject a) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("events", "Around town", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(c, 7, new Intent(c, MainActivity.class).setAction(NEWS),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(20, new Notification.Builder(c, "events")
                .setSmallIcon(R.drawable.ic_fore)
                .setContentTitle(a.optString("title"))
                .setContentText(a.optString("text"))
                .setStyle(new Notification.BigTextStyle().bigText(a.optString("text")))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }
}
