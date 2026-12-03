package com.betterddt.mobile;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * SenseVoice 语音模型下载器（约 230MB）。
 * 优先 hf-mirror，失败再走 huggingface；写入 filesDir/sensevoice/*.part，完成后原子替换。
 */
public class ModelDownloader
{
    public interface Listener
    {
        void onProgress(long done, long total);

        void onDone();

        void onError(String message);
    }

    private static final String TAG = "BetterDDT";
    private static final String[] URLS = {
        "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx",
        "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx"
    };

    private static volatile boolean running;
    private static volatile HttpURLConnection current;

    public static boolean isRunning()
    {
        return running;
    }

    public static void start(final Context ctx, final Listener listener)
    {
        if (running) return;
        running = true;
        new Thread(() -> download(ctx.getApplicationContext(), listener), "model-download").start();
    }

    public static void cancel()
    {
        running = false;
        HttpURLConnection c = current;
        if (c != null)
        {
            try { c.disconnect(); } catch (Exception ignored) {}
        }
    }

    private static void download(Context ctx, Listener listener)
    {
        File dir = new File(ctx.getFilesDir(), LocalAsr.ASSET_DIR);
        if (!dir.exists() && !dir.mkdirs())
        {
            finishError(listener, "无法创建模型目录");
            return;
        }
        File dst = new File(dir, LocalAsr.MODEL);
        File part = new File(dir, LocalAsr.MODEL + ".part");
        String lastError = "";

        for (String urlText : URLS)
        {
            if (!running)
            {
                cleanup(part);
                return;
            }
            try
            {
                Log.i(TAG, "[asr] download " + urlText);
                HttpURLConnection c = (HttpURLConnection) new URL(urlText).openConnection();
                current = c;
                c.setInstanceFollowRedirects(true);
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "BetterDDT/1.0");
                c.connect();
                int code = c.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("HTTP " + code);

                long total = c.getContentLengthLong();
                if (total <= 0) total = LocalAsr.MODEL_BYTES;

                InputStream in = c.getInputStream();
                FileOutputStream out = new FileOutputStream(part);
                byte[] buf = new byte[256 * 1024];
                long done = 0;
                long lastReport = 0;
                int n;
                while ((n = in.read(buf)) > 0)
                {
                    if (!running) throw new InterruptedException("cancelled");
                    out.write(buf, 0, n);
                    done += n;
                    long now = SystemClock.uptimeMillis();
                    if (now - lastReport > 300)
                    {
                        lastReport = now;
                        listener.onProgress(done, total);
                    }
                }
                out.flush();
                out.close();
                in.close();
                c.disconnect();
                current = null;

                if (done < LocalAsr.MODEL_BYTES_MIN)
                    throw new Exception("文件不完整（" + done + " 字节）");
                if (dst.exists() && !dst.delete()) throw new Exception("无法覆盖旧模型");
                if (!part.renameTo(dst)) throw new Exception("保存模型失败");

                running = false;
                LocalAsr.reset();
                listener.onProgress(done, done);
                listener.onDone();
                Log.i(TAG, "[asr] model ready " + done);
                return;
            }
            catch (InterruptedException ie)
            {
                cleanup(part);
                running = false;
                listener.onError("已取消");
                return;
            }
            catch (Exception e)
            {
                lastError = e.getMessage() == null ? e.toString() : e.getMessage();
                cleanup(part);
                Log.i(TAG, "[asr] download failed: " + lastError);
            }
            finally
            {
                current = null;
            }
        }
        finishError(listener, "下载失败：" + lastError);
    }

    private static void finishError(Listener listener, String message)
    {
        running = false;
        listener.onError(message);
    }

    private static void cleanup(File part)
    {
        try
        {
            if (part.exists()) part.delete();
        }
        catch (Exception ignored) {}
    }
}
