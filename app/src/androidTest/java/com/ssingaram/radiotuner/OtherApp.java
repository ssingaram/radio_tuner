package com.ssingaram.radiotuner;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.IBinder;

/** Another app playing 200 Hz and 2 kHz. Plain Java, because it starts without the app's Kotlin library. */
public class OtherApp extends Service {
    private volatile boolean on = true;
    private Thread player;

    @Override public int onStartCommand(Intent i, int flags, int id) {
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("t", "Test", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, "t").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Other app").build());
        if (player == null) { player = new Thread(this::play); player.start(); }
        return START_NOT_STICKY;
    }

    private void play() {
        AudioTrack t = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(38400).build();
        t.play();
        short[] b = new short[4800];
        long n = 0;
        while (on) {
            for (int k = 0; k < b.length; k += 2, n++) {
                double s = n / 48000.0;
                b[k] = b[k + 1] = (short) (9000 * (Math.sin(2 * Math.PI * 200 * s) + Math.sin(2 * Math.PI * 2000 * s)));
            }
            t.write(b, 0, b.length);
        }
        t.release();
    }

    @Override public void onDestroy() { on = false; }
    @Override public IBinder onBind(Intent i) { return null; }
}
