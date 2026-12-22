package org.switchboard.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

/** Rings until the user stops it. It runs apart from the page, so the sound never depends on the page loading. */
public class RingService extends Service {
    static final String STOP = "stop";
    static final String SNOOZE = "snooze";
    private static final long GIVE_UP_MS = 10 * 60 * 1000;
    static volatile boolean ringing;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaPlayer player;
    private ToneGenerator tone;
    private PowerManager.WakeLock awake;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        String what = i == null ? null : i.getAction();
        if (STOP.equals(what) || SNOOZE.equals(what)) {
            if (SNOOZE.equals(what)) WakeUp.snooze(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        if (ringing) return START_NOT_STICKY;
        ringing = true;
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "switchboard:ring");
        awake.acquire(GIVE_UP_MS + 5000);
        main.postDelayed(this::stopSelf, GIVE_UP_MS);
        play();
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) {
            v.vibrate(VibrationEffect.createWaveform(new long[]{0, 500, 700}, 0),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        }
        return START_NOT_STICKY;
    }

    private void play() {
        Uri sound = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM);
        if (sound == null) sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            player.setDataSource(this, sound);
            player.setLooping(true);
            player.prepare();
            player.start();
        } catch (Exception e) { // no alarm sound on this phone, or it can't be read
            if (player != null) player.release();
            player = null;
            beep();
        }
    }

    private void beep() {
        if (!ringing) return;
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_ALARM, 100);
            tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900);
        } catch (RuntimeException ignored) {
            // vibration still runs
        }
        main.postDelayed(this::beep, 1500);
    }

    private PendingIntent action(String what, int code) {
        return PendingIntent.getService(this, code, new Intent(this, RingService.class).setAction(what),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification notification() {
        NotificationChannel ch = new NotificationChannel("wake", "Wake-up call", NotificationManager.IMPORTANCE_HIGH);
        ch.setSound(null, null); // the service makes the sound itself
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        PendingIntent open = PendingIntent.getActivity(this, 3, new Intent(this, WakeActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, "wake")
                .setSmallIcon(R.drawable.ic_fore)
                .setContentTitle("Wake up!")
                .setCategory(Notification.CATEGORY_ALARM)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setContentIntent(open)
                .setFullScreenIntent(open, true)
                .addAction(new Notification.Action.Builder(null, "I'm up", action(STOP, 4)).build())
                .addAction(new Notification.Action.Builder(null, "5 more minutes", action(SNOOZE, 5)).build())
                .build();
    }

    @Override
    public void onDestroy() {
        ringing = false;
        main.removeCallbacksAndMessages(null);
        if (player != null) player.release();
        if (tone != null) tone.release();
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null) v.cancel();
        if (awake != null && awake.isHeld()) awake.release();
        WakeActivity.close();
        super.onDestroy();
    }
}
