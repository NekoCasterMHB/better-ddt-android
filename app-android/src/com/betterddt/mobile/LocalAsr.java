package com.betterddt.mobile;

import android.content.Context;
import android.util.Log;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 本地离线语音识别：sherpa-onnx + SenseVoiceSmall int8（zh/en/ja/ko/yue，带标点/ITN）。
 * 模型与 tokens 打包在 assets/sensevoice/，首次使用时解压到 filesDir。
 * 16kHz 单声道 PCM 输入，非流式：说完一次解码（手机上通常 0.2–0.5s）。
 */
public class LocalAsr
{
    private static final String TAG = "BetterDDT";
    public static final String ASSET_DIR = "sensevoice";
    public static final String MODEL = "model.int8.onnx";
    public static final String TOKENS = "tokens.txt";

    /** 官方模型大小（字节），用于校验下载是否完整 */
    public static final long MODEL_BYTES = 239233841L;
    /** 允许的最低大小（防止半截文件被当成模型） */
    public static final long MODEL_BYTES_MIN = 200L * 1024 * 1024;

    private static OfflineRecognizer recognizer;
    private static volatile boolean initializing;

    /** 首次调用会解压约 230MB 模型并加载，耗时数秒；之后复用。 */
    public static synchronized void init(Context ctx) throws Exception
    {
        if (recognizer != null) return;
        if (initializing) throw new IllegalStateException("本地识别正在初始化");
        initializing = true;
        try
        {
            File dir = ensureFiles(ctx);
            OfflineSenseVoiceModelConfig sv = OfflineSenseVoiceModelConfig.builder()
                .setModel(new File(dir, MODEL).getAbsolutePath())
                .setLanguage("zh")
                .setInverseTextNormalization(true)
                .build();
            OfflineModelConfig model = OfflineModelConfig.builder()
                .setSenseVoice(sv)
                .setTokens(new File(dir, TOKENS).getAbsolutePath())
                .setNumThreads(2)
                .setDebug(false)
                .setProvider("cpu")
                .build();
            OfflineRecognizerConfig cfg = OfflineRecognizerConfig.builder()
                .setFeatureConfig(FeatureConfig.builder()
                    .setSampleRate(16000).setFeatureDim(80).build())
                .setOfflineModelConfig(model)
                .setDecodingMethod("greedy_search")
                .build();
            recognizer = new OfflineRecognizer(cfg);
            Log.i(TAG, "[asr] local SenseVoice ready: " + dir);
        }
        catch (Exception e)
        {
            initializing = false;
            throw e;
        }
    }

    public static boolean isReady()
    {
        return recognizer != null;
    }

    /** PCM16（任意采样率，内部会重采样）→ 文本 */
    public static String recognizePcm16(short[] pcm, int sampleRate)
    {
        if (recognizer == null) throw new IllegalStateException("本地识别未初始化");
        float[] samples = new float[pcm.length];
        for (int i = 0; i < pcm.length; i++) samples[i] = pcm[i] / 32768.0f;
        return recognizeSamples(samples, sampleRate);
    }

    public static String recognizeSamples(float[] samples, int sampleRate)
    {
        OfflineStream stream = recognizer.createStream();
        try
        {
            stream.acceptWaveform(samples, sampleRate);
            recognizer.decode(stream);
            OfflineRecognizerResult r = recognizer.getResult(stream);
            return r == null ? "" : r.getText();
        }
        finally
        {
            stream.release();
        }
    }

    /** WAV（RIFF/PCM16，可多声道）→ 文本；VoiceRecorder 产出的就是 16k 单声道 WAV */
    public static String recognizeWav(byte[] wav) throws Exception
    {
        if (wav == null || wav.length < 44) throw new Exception("WAV 数据为空");
        int rate = 16000, channels = 1, bits = 16, dataOff = -1, dataLen = 0;
        int pos = 12;
        while (pos + 8 <= wav.length)
        {
            String id = new String(wav, pos, 4, StandardCharsets.US_ASCII);
            int sz = le32(wav, pos + 4);
            if ("fmt ".equals(id) && pos + 8 + 16 <= wav.length)
            {
                channels = Math.max(1, le16(wav, pos + 10));
                rate = le32(wav, pos + 12);
                bits = le16(wav, pos + 22);
            }
            else if ("data".equals(id))
            {
                dataOff = pos + 8;
                dataLen = Math.min(sz, wav.length - dataOff);
                break;
            }
            pos += 8 + sz + (sz & 1);
        }
        if (dataOff < 0 || dataLen <= 0) throw new Exception("WAV 缺少 data 块");
        if (bits != 16) throw new Exception("只支持 16-bit PCM WAV");

        int frames = dataLen / 2 / channels;
        float[] samples = new float[frames];
        for (int i = 0; i < frames; i++)
        {
            int sum = 0;
            for (int c = 0; c < channels; c++)
            {
                int off = dataOff + (i * channels + c) * 2;
                sum += (short) (wav[off] & 0xFF | (wav[off + 1] << 8));
            }
            samples[i] = (sum / (float) channels) / 32768.0f;
        }
        return recognizeSamples(samples, rate);
    }

    // ------------------------------------------------------------ 模型文件

    /** 模型文件位置（下载后存放在 App 私有目录，不打进 APK） */
    public static File modelFile(Context ctx)
    {
        return new File(new File(ctx.getFilesDir(), ASSET_DIR), MODEL);
    }

    /** 已解压到私有目录（可直接加载） */
    public static boolean hasExtractedModel(Context ctx)
    {
        File f = modelFile(ctx);
        return f.exists() && f.length() >= MODEL_BYTES_MIN;
    }

    /** 私有目录已有模型，或 APK 内置了模型（首次识别时自动解压） */
    public static boolean hasModel(Context ctx)
    {
        if (hasExtractedModel(ctx)) return true;
        try (InputStream in = ctx.getAssets().open(ASSET_DIR + "/" + MODEL))
        {
            return true;
        }
        catch (Exception e)
        {
            return false;
        }
    }

    /** 模型重新下载后调用，清掉旧 recognizer，下次识别时重新加载 */
    public static synchronized void reset()
    {
        if (recognizer != null)
        {
            try { recognizer.release(); } catch (Exception ignored) {}
            recognizer = null;
        }
        initializing = false;
    }

    private static File ensureFiles(Context ctx) throws Exception
    {
        File dir = new File(ctx.getFilesDir(), ASSET_DIR);
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建模型目录");
        copyAsset(ctx, TOKENS, new File(dir, TOKENS), 1024);

        File model = new File(dir, MODEL);
        if (!model.exists() || model.length() < MODEL_BYTES_MIN)
        {
            // 开发包里可能仍内置模型；正式 APK 不含模型，需要用户在设置里下载
            try
            {
                copyAsset(ctx, MODEL, model, 1024 * 1024);
            }
            catch (Exception e)
            {
                throw new Exception("语音模型未下载，请在 设置 → 语音设置 下载");
            }
        }
        return dir;
    }

    private static void copyAsset(Context ctx, String name, File dst, long minSize) throws Exception
    {
        if (dst.exists() && dst.length() > minSize) return;
        Log.i(TAG, "[asr] extracting " + name);
        InputStream in = ctx.getAssets().open(ASSET_DIR + "/" + name);
        File tmp = new File(dst.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp))
        {
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        finally
        {
            in.close();
        }
        if (dst.exists() && !dst.delete()) throw new Exception("无法覆盖旧模型文件");
        if (!tmp.renameTo(dst)) throw new Exception("模型文件写入失败");
    }

    private static int le16(byte[] b, int off)
    {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int off)
    {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }
}
