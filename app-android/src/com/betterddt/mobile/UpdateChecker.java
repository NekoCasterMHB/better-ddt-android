package com.betterddt.mobile;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 启动更新检测（与桌面端共用同一个 Worker，路径区分）：
 *   GET https://ddt-update.orange-trees.com/android/version → {version,url,notes}
 *   GET https://ddt-update.orange-trees.com/android/download/<版本> → APK（R2 直出）
 *
 * 每次启动都查一次；失败静默。发现新版本弹窗，确认后系统下载器下载并拉起安装。
 */
public class UpdateChecker
{
    private static final String API = "https://ddt-update.orange-trees.com/android/version";
    private static final String DOWNLOAD_BASE = "https://ddt-update.orange-trees.com/android/download/";
    private static final String TAG = "UpdateCheck";

    private static volatile long pendingId = -1;
    private static boolean receiverReady;

    public static void registerReceiver(Context ctx)
    {
        if (receiverReady) return;
        receiverReady = true;
        final BroadcastReceiver r = new BroadcastReceiver()
        {
            @Override
            public void onReceive(Context c, Intent intent)
            {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id < 0 || id != pendingId) return;
                pendingId = -1;
                DownloadManager dm = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
                Uri uri = dm == null ? null : dm.getUriForDownloadedFile(id);
                if (uri == null)
                {
                    Toast.makeText(c, "更新包下载失败，请重试", Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try
                {
                    c.startActivity(i);
                }
                catch (Exception e)
                {
                    Toast.makeText(c, "无法拉起安装：请允许安装未知应用", Toast.LENGTH_LONG).show();
                }
            }
        };
        IntentFilter f = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        try
        {
            if (Build.VERSION.SDK_INT >= 33)
                ctx.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
            else
                ctx.registerReceiver(r, f);
        }
        catch (Exception ignored) {}
    }

    public static void checkOnLaunch(final Activity activity)
    {
        check(activity, false);
    }

    /** 设置 → 关于 里的「检测更新」：无论有没有新版都给明确反馈 */
    public static void checkManually(final Activity activity)
    {
        Toast.makeText(activity, "正在检查更新…", Toast.LENGTH_SHORT).show();
        check(activity, true);
    }

    private static void check(final Activity activity, final boolean manual)
    {
        final String current = versionName(activity);
        new Thread(() ->
        {
            try
            {
                JSONObject j = getJson(API, current);
                String latest = j.optString("version", "").replaceFirst("^[vV]", "").trim();
                if (latest.isEmpty())
                {
                    if (manual) toast(activity, "没有可用的版本信息");
                    return;
                }
                String notes = j.optString("notes", "");
                String url = j.optString("url", "");
                int cmp = compare(latest, current);
                Log.i(TAG, "latest=" + latest + " current=" + current + " cmp=" + cmp);
                if (cmp <= 0)
                {
                    if (manual) toast(activity, "已是最新版本 v" + current);
                    return;
                }
                if (url.isEmpty()) url = DOWNLOAD_BASE + latest;
                final String fu = url;
                final String fv = latest;
                final String fn = notes;
                activity.runOnUiThread(() -> prompt(activity, fv, fn, fu));
            }
            catch (Throwable t)
            {
                Log.i(TAG, "check failed: " + t);
                if (manual) toast(activity, "检查更新失败：" + t);
            }
        }, "update-check").start();
    }

    private static void toast(final Activity activity, final String msg)
    {
        activity.runOnUiThread(() ->
        {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
        });
    }

    private static void prompt(final Activity activity, String version, String notes, final String url)
    {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        String msg = notes == null || notes.trim().isEmpty()
            ? "有新版本可用，建议更新到最新版。" : notes.trim();
        NiceDialog.create(activity)
            .title("发现新版本 v" + version)
            .message(msg)
            .positive("立即更新", () -> download(activity, version, url))
            .negative("以后再说", null)
            .create()
            .show();
    }

    private static void download(Activity activity, String version, String url)
    {
        if (pendingId != -1)
        {
            Toast.makeText(activity, "更新包正在下载，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        try
        {
            DownloadManager dm = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) throw new IllegalStateException("no DownloadManager");
            String name = "BetterDDT-v" + version + ".apk";
            File dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir != null)
            {
                File old = new File(dir, name);
                if (old.exists()) old.delete();
            }
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle("弹弹堂登录器 v" + version);
            req.setDescription("正在下载安装包");
            req.setMimeType("application/vnd.android.package-archive");
            req.setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, name);
            req.setAllowedOverMetered(true);
            pendingId = dm.enqueue(req);
            Toast.makeText(activity, "开始下载更新包，完成后会自动拉起安装", Toast.LENGTH_LONG).show();
        }
        catch (Exception e)
        {
            Toast.makeText(activity, "下载失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static String versionName(Activity activity)
    {
        try
        {
            String v = activity.getPackageManager()
                .getPackageInfo(activity.getPackageName(), 0).versionName;
            if (v != null && !v.isEmpty()) return v.replaceFirst("^[vV]", "");
        }
        catch (Exception ignored) {}
        return "1.0";
    }

    private static JSONObject getJson(String url, String current) throws Exception
    {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(6000);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "BetterDDT/" + current);
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (is == null) throw new IllegalStateException("HTTP " + code);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        c.disconnect();
        if (code >= 400) throw new IllegalStateException("HTTP " + code);
        return new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
    }

    /** 逐段数字比较：0.10.0 > 0.9.9；返回 >0 表示 a 更新 */
    static int compare(String a, String b)
    {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++)
        {
            int x = i < pa.length ? num(pa[i]) : 0;
            int y = i < pb.length ? num(pb[i]) : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    private static int num(String s)
    {
        s = s.replaceFirst("^[vV]", "");
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < s.length(); i++)
        {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') d.append(ch);
            else break;
        }
        try
        {
            return Integer.parseInt(d.toString());
        }
        catch (Exception e)
        {
            return 0;
        }
    }
}
