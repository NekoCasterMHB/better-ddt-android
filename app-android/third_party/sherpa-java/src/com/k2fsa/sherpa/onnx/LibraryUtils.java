package com.k2fsa.sherpa.onnx;

/**
 * Android 版加载器：原生库已随 APK 打包在 lib/arm64-v8a/
 * （libsherpa-onnx-jni.so / libsherpa-onnx-c-api.so / libsherpa-onnx-cxx-api.so / libonnxruntime.so）。
 * 官方原版面向 JVM（-Djava.library.path 或 jar 内资源），这里简化为 System.loadLibrary。
 */
public class LibraryUtils {
    private static boolean loaded = false;

    public static void load() {
        if (loaded) {
            return;
        }
        // JNI 层依赖 onnxruntime 与 c-api/cxx-api，先加载 onnxruntime 更稳妥
        System.loadLibrary("onnxruntime");
        System.loadLibrary("sherpa-onnx-jni");
        loaded = true;
    }
}
