package com.betterddt.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * 前台保活：只要还有账号标签（在线），就保持进程不被系统冻结/回收。
 * 熄屏时再持一个 PARTIAL_WAKE_LOCK —— 否则 CPU 会进入 suspend，
 * Java 侧每 100ms 的后台 tick / WebView 的 evaluateJavascript 都停了，
 * 游戏心跳发不出去，服务器就会把账号踢下线。
 *
 * 注意：亮屏时不持锁（省电），只在 ACTION_SCREEN_OFF ~ ACTION_SCREEN_ON 之间持有。
 */
public class KeepAliveService extends Service
{
    private static final String CHANNEL = "bddt_keepalive";
    private static final int NOTIF_ID = 0xBDD;

    private PowerManager.WakeLock wakeLock;
    private BroadcastReceiver screenReceiver;

    public static void start(Context ctx)
    {
        try
        {
            Intent i = new Intent(ctx, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        }
        catch (Exception ignored) {}
    }

    public static void stop(Context ctx)
    {
        try { ctx.stopService(new Intent(ctx, KeepAliveService.class)); }
        catch (Exception ignored) {}
    }

    @Override
    public void onCreate()
    {
        super.onCreate();
        createChannel();
        try
        {
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
            Notification n = b.setContentTitle("弹弹堂登录器")
                .setContentText("账号保活中（熄屏也保持在线）")
                .setSmallIcon(getApplicationInfo().icon)
                .setOngoing(true)
                .build();
            startForeground(NOTIF_ID, n);
        }
        catch (Exception ignored) {}

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterDDT:keepAlive");

        screenReceiver = new BroadcastReceiver()
        {
            @Override
            public void onReceive(Context c, Intent intent)
            {
                String action = intent == null ? "" : intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action)) acquireLock();
                else if (Intent.ACTION_SCREEN_ON.equals(action)) releaseLock();
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        try
        {
            if (Build.VERSION.SDK_INT >= 33)
                registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            else
                registerReceiver(screenReceiver, f);
        }
        catch (Exception ignored) {}

        // 服务在熄屏状态下被拉起来（START_STICKY 重启）时，立即持锁
        if (pm != null && !pm.isInteractive()) acquireLock();
    }

    private void createChannel()
    {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "后台保活",
            NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        try { ch.setSound(null, null); } catch (Exception ignored) {}
        nm.createNotificationChannel(ch);
    }

    private void acquireLock()
    {
        try
        {
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire();
        }
        catch (Exception ignored) {}
    }

    private void releaseLock()
    {
        try
        {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        }
        catch (Exception ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId)
    {
        // 进程被杀后账号状态（标签）也一起丢了，重启服务没有意义，避免留下僵尸通知
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy()
    {
        releaseLock();
        try { if (screenReceiver != null) unregisterReceiver(screenReceiver); }
        catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent)
    {
        return null;
    }
}
