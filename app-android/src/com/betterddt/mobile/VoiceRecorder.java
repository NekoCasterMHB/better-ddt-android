package com.betterddt.mobile;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.ByteArrayOutputStream;

/**
 * 麦克风录音 → 16kHz / 单声道 / 16-bit PCM → WAV。
 * 16kHz 单声道 16-bit PCM，时长上限 120 秒（sherpa-onnx / 常见 ASR 通用格式）。
 */
public class VoiceRecorder
{
    public static final int SAMPLE_RATE = 16000;
    public static final int MAX_SECONDS = 120;

    public interface Listener
    {
        /** 录满上限（120 秒）时回调，由调用方决定何时 stop */
        void onLimit();
    }

    private AudioRecord record;
    private Thread worker;
    private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
    private volatile boolean running;
    private volatile int bytes;
    private volatile float level;
    private long startedAt;

    /** 开始录音；失败返回 false（没有权限、麦克风被占用或设备不支持）。 */
    @SuppressLint("MissingPermission")
    public boolean start(final Listener listener)
    {
        if (running) return true;

        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) min = SAMPLE_RATE * 2;
        int bufSize = Math.max(min * 2, SAMPLE_RATE * 2);

        try
        {
            record = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize);
            if (record.getState() != AudioRecord.STATE_INITIALIZED)
            {
                release();
                return false;
            }
            synchronized (pcm) { pcm.reset(); }
            bytes = 0;
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
            {
                release();
                return false;
            }
        }
        catch (Exception e)
        {
            release();
            return false;
        }

        running = true;
        startedAt = System.currentTimeMillis();
        worker = new Thread(() ->
        {
            byte[] buf = new byte[4096];
            while (running)
            {
                int n;
                try
                {
                    n = record == null ? 0 : record.read(buf, 0, buf.length);
                }
                catch (Exception e)
                {
                    break;
                }
                if (n <= 0)
                {
                    // ERROR_DEAD_OBJECT 等硬错误直接退出，其余（如短暂 -1）继续
                    if (n != AudioRecord.ERROR_INVALID_OPERATION
                        && n != AudioRecord.ERROR_BAD_VALUE
                        && n != AudioRecord.ERROR_DEAD_OBJECT)
                    {
                        continue;
                    }
                    break;
                }
                synchronized (pcm)
                {
                    pcm.write(buf, 0, n);
                }
                long sum = 0;
                int samples = n / 2;
                for (int i = 0; i + 1 < n; i += 2)
                {
                    short v = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
                    sum += (long) v * v;
                }
                level = samples > 0
                    ? Math.min(1f, (float) Math.sqrt(sum / (double) samples) / 7000f) : 0f;
                bytes += n;
                if (bytes >= MAX_SECONDS * SAMPLE_RATE * 2)
                {
                    running = false;
                    if (listener != null) listener.onLimit();
                    break;
                }
            }
        }, "voice-rec");
        worker.start();
        return true;
    }

    public boolean isRecording()
    {
        return running;
    }

    public long seconds()
    {
        return running ? (System.currentTimeMillis() - startedAt) / 1000 : 0;
    }

    /** 录音时长（秒，带小数） */
    public float secondsFloat()
    {
        return running ? (System.currentTimeMillis() - startedAt) / 1000f : 0f;
    }

    /** 当前音量 0..1（RMS） */
    public float level()
    {
        return level;
    }

    /** 停止录音并返回 WAV；没有采集到声音时返回 null。 */
    public byte[] stop()
    {
        running = false;
        joinWorker();
        byte[] data;
        synchronized (pcm) { data = pcm.toByteArray(); }
        release();
        if (data.length == 0) return null;
        return toWav(data);
    }

    /** 放弃录音，释放麦克风 */
    public void cancel()
    {
        running = false;
        joinWorker();
        release();
    }

    private void joinWorker()
    {
        if (worker != null)
        {
            try { worker.join(1500); } catch (InterruptedException ignored) {}
            worker = null;
        }
    }

    private void release()
    {
        running = false;
        if (record != null)
        {
            try { record.stop(); } catch (Exception ignored) {}
            try { record.release(); } catch (Exception ignored) {}
            record = null;
        }
    }

    /** 16-bit PCM → WAV（44 字节头：PCM、单声道、16kHz）。 */
    public static byte[] toWav(byte[] pcm)
    {
        int n = pcm.length;
        byte[] out = new byte[44 + n];
        writeAscii(out, 0, "RIFF");
        putInt(out, 4, 36 + n);
        writeAscii(out, 8, "WAVE");
        writeAscii(out, 12, "fmt ");
        putInt(out, 16, 16);
        putShort(out, 20, 1);          // PCM
        putShort(out, 22, 1);          // 单声道
        putInt(out, 24, SAMPLE_RATE);
        putInt(out, 28, SAMPLE_RATE * 2);
        putShort(out, 32, 2);
        putShort(out, 34, 16);
        writeAscii(out, 36, "data");
        putInt(out, 40, n);
        System.arraycopy(pcm, 0, out, 44, n);
        return out;
    }

    private static void writeAscii(byte[] b, int off, String s)
    {
        for (int i = 0; i < s.length(); i++) b[off + i] = (byte) s.charAt(i);
    }

    private static void putInt(byte[] b, int off, int v)
    {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    private static void putShort(byte[] b, int off, int v)
    {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
    }
}
