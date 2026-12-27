package io.github.ctfrookie.trackmap;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 前台定位服务：让「记录轨迹」在锁屏 / 切后台时还能连续采点。
 * 采到的点经 LocationBus 交给 MainActivity，再 evaluateJavascript 喂给页面。
 *
 * 关键：系统定位开关（GPS / 位置信息）可能在服务起来之后才被打开，
 * 所以不能只在启动时判断一次 provider，而是每 5 秒巡检一轮（ensureUpdates）。
 */
public class LocationService extends Service implements LocationListener {

    static final String ACTION_START = "io.github.ctfrookie.trackmap.START";
    static final String ACTION_STOP = "io.github.ctfrookie.trackmap.STOP";

    private static final String CHANNEL_ID = "tracking";
    private static final int NOTI_ID = 4210;
    private static final long POLL_MS = 5000L;

    private LocationManager lm;
    private boolean gpsOn;
    private boolean netOn;

    private final Handler worker = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            ensureUpdates();
            worker.postDelayed(this, POLL_MS);
        }
    };

    static Intent startIntent(Context ctx) {
        return new Intent(ctx, LocationService.class).setAction(ACTION_START);
    }

    static Intent stopIntent(Context ctx) {
        return new Intent(ctx, LocationService.class).setAction(ACTION_STOP);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        startInForeground();
        ensureUpdates();
        worker.removeCallbacks(poll);
        worker.postDelayed(poll, POLL_MS);
        return START_STICKY;
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null
                && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "轨迹记录", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("记录轨迹时显示，锁屏后仍会持续定位");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }

        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                        ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                        : PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        Notification noti = b.setContentTitle("正在记录轨迹")
                .setContentText("轨迹地图在后台持续定位，回到应用可结束记录")
                .setSmallIcon(R.drawable.ic_stat_track)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTI_ID, noti, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } else {
            startForeground(NOTI_ID, noti);
        }
    }

    /**
     * 按当前 provider 的开关状态对齐订阅关系。
     * 开关状态和上一次一致就什么都不做，所以每 5 秒调一次也不费电。
     */
    private void ensureUpdates() {
        if (lm == null) lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (lm == null) return;

        boolean gpsEnabled = false, netEnabled = false;
        try {
            gpsEnabled = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        } catch (Exception ignored) {
        }
        try {
            netEnabled = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (Exception ignored) {
        }

        if (gpsEnabled == gpsOn && netEnabled == netOn) return;

        try { lm.removeUpdates(this); } catch (Exception ignored) {}
        gpsOn = false;
        netOn = false;

        if (gpsEnabled) {
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper());
                gpsOn = true;
            } catch (SecurityException | IllegalArgumentException ignored) {
            }
        }
        if (netEnabled) {
            try {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 0f, this, Looper.getMainLooper());
                netOn = true;
            } catch (SecurityException | IllegalArgumentException ignored) {
            }
        }

        // 刚打开开关时先拿一个已知点，别让页面空等第一帧
        if (gpsOn) lastKnown(LocationManager.GPS_PROVIDER);
        if (netOn) lastKnown(LocationManager.NETWORK_PROVIDER);
    }

    private void lastKnown(String provider) {
        try {
            Location last = lm.getLastKnownLocation(provider);
            if (last != null) LocationBus.publish(last);
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
    }

    private void stopUpdates() {
        worker.removeCallbacks(poll);
        if (lm != null) {
            try { lm.removeUpdates(this); } catch (Exception ignored) {}
        }
        gpsOn = false;
        netOn = false;
    }

    @Override
    public void onLocationChanged(Location location) {
        if (location != null) LocationBus.publish(location);
    }

    @Override
    public void onProviderEnabled(String provider) {
        ensureUpdates();
    }

    @Override
    public void onProviderDisabled(String provider) {
        ensureUpdates();
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }

    @Override
    public void onDestroy() {
        stopUpdates();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
