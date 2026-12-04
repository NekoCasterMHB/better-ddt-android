# 弹弹堂 Android 客户端 · 本地离线语音输入（ASR）方案 v1

> 目标：在**不联网上传音频**的前提下，把玩家说的话识别成文字并填入弹弹堂（Flash/Ruffle）聊天框。
> 本文档供其他 AI Agent / 开发者复用。全部实现位于本仓库 `app-android/src/com/betterddt/mobile/`。

---

## 0. 给 AI Agent 的接入 Prompt（可直接复制）

```text
请参考《弹弹堂 Android 客户端本地离线语音输入（ASR）方案 v1》，把本地离线语音输入集成到当前 Android 项目：

1. 先探索项目：是否已有 WebView/Flash(Ruffle) 容器、麦克风权限、设置页、是否使用 Gradle（本项目是无 Gradle，aapt2+javac+d8 打包）。
2. 移植三块代码：LocalAsr（sherpa-onnx + SenseVoiceSmall int8 识别）、VoiceRecorder（16k 单声道 PCM→WAV）、ModelDownloader（约 230MB 模型下载，hf-mirror 优先）。
3. 程序化接入：
   - 语音开关、屏蔽游戏输入法开关、模型下载/进度/取消、按住说话测试按钮；
   - 按住游戏内麦克风按钮录音，松开识别；上滑 90dp 取消；
   - 识别结果通过 WebView 向 window 派发 keydown 事件逐字注入（不要用剪贴板，Flash 收不到）；
   - 识别与模型加载全部放到后台线程，结果回主线程注入。
4. 严格遵守：16kHz/单声道/16-bit；模型文件校验 >=200MB；音频不上传；不打印用户语音内容到崩溃日志。
5. 给出可运行验证：assets/sensevoice/zh.wav 自测（无需麦克风）+ 真机按住说话。
```

---

## 1. 能力概览

| 项 | 结论 |
| :--- | :--- |
| 引擎 | sherpa-onnx（JNI）+ SenseVoiceSmall int8 |
| 语言 | 中/英/日/韩/粤（默认 `language="zh"`，带标点、ITN 数字规范化） |
| 模式 | 非流式：录完一次性解码 |
| 延迟 | 手机 CPU 2 线程，3~5 秒语音约 0.2~0.5s 解码 |
| 网络 | 识别完全离线；只有**首次下载模型**需要网络 |
| 音频 | 16 kHz / 单声道 / 16-bit PCM；单次最长 120 秒 |
| 模型 | `model.int8.onnx` ≈ 229MB + `tokens.txt` ≈ 309KB |
| 文本落点 | 通过 WebView JS 向 Flash 派发键盘事件，逐字填入聊天框 |

---

## 2. 架构与文件清单

```
app-android/
├── assets/sensevoice/
│   ├── model.int8.onnx      # 229MB，可选内置（开发包内置，正式包可去掉靠下载）
│   ├── tokens.txt           # 词表
│   ├── zh.wav               # 自测音频（不依赖麦克风）
│   └── LICENSE
├── libs/arm64-v8a/
│   ├── libonnxruntime.so
│   ├── libsherpa-onnx-c-api.so
│   ├── libsherpa-onnx-cxx-api.so
│   └── libsherpa-onnx-jni.so
└── src/com/betterddt/mobile/
    ├── LocalAsr.java        # 模型解压/加载、PCM/WAV → 文本
    ├── VoiceRecorder.java   # AudioRecord 录音 → WAV
    ├── ModelDownloader.java # 模型下载（hf-mirror → huggingface 回退）
    ├── MainActivity.java    # 权限、两个入口、识别线程、注入、设置页
    └── GameTab.java         # WebView JS：injectText / setBlockGameIme
```

第三方 Java 封装在 `app-android/third_party/sherpa-java/src/com/k2fsa/sherpa/onnx/`（`OfflineRecognizer` 等）。

---

## 3. 依赖与打包

本项目**没有 Gradle**，用 `tools/build_app.py`（aapt2 + javac + d8 + apksigner）：

- `res/` → aapt2 编译
- `src/` + `third_party/sherpa-java/src` → javac
- `libs/<abi>/*.so` → 打进 APK 的 `lib/<abi>/`
- `assets/` 整体压进 APK（**含模型时 APK 约 280MB**；想要小包就把 `assets/sensevoice/model.int8.onnx` 移出发布包，改为运行时下载）

Manifest 需要：

```xml
<uses-permission android:name="android.permission.RECORD_AUDIO"/>
<uses-permission android:name="android.permission.INTERNET"/> <!-- 仅模型下载 -->
```

> 若用 Gradle 项目：把 `libs/arm64-v8a/*.so` 放到 `src/main/jniLibs/arm64-v8a/`，assets 放 `src/main/assets/sensevoice/`，并把 `third_party/sherpa-java/src` 作为源码目录。

---

## 4. 模型管理

### 4.1 来源

```
https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx
https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx
```

`tokens.txt` 同仓库；`ModelDownloader` 先试 hf-mirror，失败再走 huggingface。

### 4.2 文件落点与校验

- 私有目录：`context.getFilesDir()/sensevoice/`
- 下载写 `model.int8.onnx.part`，完成且 `>= 200MB` 才原子 rename 成正式文件
- 官方大小常量：`LocalAsr.MODEL_BYTES = 239233841`，最低阈值 `MODEL_BYTES_MIN = 200MB`
- `LocalAsr.hasModel()`：私有目录有 **或** APK assets 里内置
- `LocalAsr.hasExtractedModel()`：私有目录已就绪
- 下载完成后调用 `LocalAsr.reset()`，下次识别重新加载新模型

### 4.3 解压内置模型

首次识别时 `ensureFiles()` 把 assets 里的 `model.int8.onnx` / `tokens.txt` 复制到 `filesDir/sensevoice/`（1MB 缓冲，`.tmp` 后 rename），之后直接加载私有目录文件。

---

## 5. 识别 API（LocalAsr）

```java
// 一次性初始化（首次解压+加载需数秒，重复调用安全）
LocalAsr.init(Context ctx) throws Exception;
boolean LocalAsr.isReady();
LocalAsr.reset();                                  // 换模型后调用

String LocalAsr.recognizeWav(byte[] wav) throws Exception;
String LocalAsr.recognizePcm16(short[] pcm, int sampleRate);
String LocalAsr.recognizeSamples(float[] samples, int sampleRate);
```

内部配置（`init`）：

```java
OfflineSenseVoiceModelConfig  // model=model.int8.onnx, language="zh", ITN=true
OfflineModelConfig            // tokens=tokens.txt, numThreads=2, provider="cpu", debug=false
FeatureConfig                 // sampleRate=16000, featureDim=80
decodingMethod = "greedy_search"
```

- `recognizeWav` 自己解析 RIFF：支持 16-bit PCM、任意声道（取均值降混）、任意采样率（sherpa 内部重采样）
- 返回原始文本（可能带标点），调用方负责 `trim()` 和去换行
- 非线程安全：识别串行调用（本项目所有调用都在单个 `asr` 线程）

---

### 5.1 最小可运行示例（识别）

```java
// 后台线程
new Thread(() -> {
    try {
        LocalAsr.init(context);                 // 首次会解压/加载模型
        byte[] wav = recorder.stop();           // 来自 VoiceRecorder
        String text = LocalAsr.recognizeWav(wav).trim()
            .replace('', ' ').replace('
', ' ');
        runOnUiThread(() -> {
            if (!text.isEmpty()) gameTab.injectText(text);
        });
    } catch (Exception e) {
        runOnUiThread(() -> toast("识别失败：" + e.getMessage()));
    }
}, "asr").start();
```

---

## 6. 录音（VoiceRecorder）

```java
VoiceRecorder r = new VoiceRecorder();
boolean ok = r.start(listener);   // AudioRecord: MIC / 16000Hz / MONO / PCM16
r.isRecording(); r.seconds(); r.secondsFloat(); r.level(); // level=0..1 RMS
byte[] wav = r.stop();            // 停止并返回 44 字节头 + PCM 的 WAV；无数据返回 null
r.cancel();                       // 放弃录音，只释放麦克风
```

- 上限 120 秒：达到后自动停采并回调 `Listener.onLimit()`，由调用方决定停止/识别
- 读线程 4KB 缓冲，硬错误（`ERROR_DEAD_OBJECT` 等）退出，短暂负值继续
- `stop()` 会 `worker.join(1500ms)` 再取数据，保证 WAV 完整

---

## 7. 两条交互链路

### 7.1 左下角麦克风（按住说话，主入口）

1. `ACTION_DOWN` → `startMicRecording()`
   - 检查 `store.voiceEnabled()`、当前激活标签、`RECORD_AUDIO` 权限（无权限则请求并挂起 `pendingMicStart`）
   - 开始录音，按钮变绿「录音中」，显示语音悬浮层（音量动画）
2. `ACTION_MOVE` → 手指上滑超过 `90dp` 进入「松开取消」态（悬浮层变色）
3. `ACTION_UP` → 未取消则 `stopMicAndRecognize()`：停录 → 后台线程 `LocalAsr.init/recognizeWav` → 主线程把文本注入当前标签聊天框

### 7.2 右侧「语音」按钮（点击开始/再点结束）

- `startVoiceRecording()`：开始录音，按钮文字 `录音 03s`（500ms 刷新）
- `stopVoiceAndTranscribe()`：停录 → 后台识别 → `tab.injectText(text)` → Toast「已填入聊天框」

### 7.3 识别结果处理

```java
String clean = text.trim().replace('\r', ' ').replace('\n', ' ');
if (clean.isEmpty()) toast("没识别到语音内容");
else tab.injectText(clean);
```

> 不自动回车发送；需要发送时调用 `sendVoiceText()`（先确保聊天框焦点，再注入，400ms 后 `fireKey("Enter")`）。

---

## 8. 文本注入与输入法屏蔽（关键）

### 8.1 为什么不用剪贴板 / `document.execCommand`

游戏是 **Flash（Ruffle）**，DOM 里没有真实 input。聊天框焦点在 Flash 内部，剪贴板与 execCommand 都无效。可行方式是给 `window` 派发**键盘事件**，由 Ruffle 的键盘处理器转给 AVM2。

`GameTab.injectText(String)` 实际执行的 JS：

```js
var p = document.querySelector('ruffle-player');
p.setAttribute('tabindex','0'); p.focus();
p.dispatchEvent(new FocusEvent('focusin', {bubbles:true}));
for (每个 code point ch) {
  window.dispatchEvent(new KeyboardEvent('keydown', {
    key: ch, code:'', keyCode:0, which:0, bubbles:true, cancelable:true
  }));
}
```

要点：
- 逐 **code point** 派发，emoji/生僻字不会被拆坏
- 跳过 `\r\n`
- 字符串用 `jsString()` 转义（`"` `\` 换行、`U+2028/U+2029`、控制字符）
- **前提**：游戏里已经点开聊天输入框并让 Flash 拿到键盘焦点；否则事件会被丢弃

### 8.2 屏蔽系统输入法

设置页「屏蔽游戏输入法」：`GameTab.setBlockGameIme(true)` 会设置 `window.__ddtBlockIme=true`，并 blur Ruffle shadow DOM 里的 `#virtual-keyboard`，避免点击聊天框弹出系统键盘遮挡画面。语音输入开启时默认启用。

---

## 9. 权限、生命周期与线程

- 权限：`RECORD_AUDIO`（`targetSdk 34`，运行时申请）；拒绝后 `pendingMicStart` 在 `onRequestPermissionsResult` 里续跑
- 线程模型：
  - 录音：`VoiceRecorder` 自带 `voice-rec` 线程
  - 识别/加载：`asr` 线程（`LocalAsr.init` 首次可能阻塞数秒，**绝不能放主线程**）
  - 模型下载：`model-download` 线程，进度 300ms 节流回调
  - 所有 UI 更新 `ui.post(...)`
- 退出：`onDestroy()` 调 `cancelVoice()` / `cancelVoiceTest()` / `cancelMicRecording()`；`LocalAsr` 的 recognizer 为静态单例，进程存活期间复用
- 切标签：录音绑定 `micTabId/voiceTabId`，识别完成时标签已关则只 Toast 结果，不注入

---

## 10. 性能与资源

| 指标 | 实测/设计值 |
| :--- | :--- |
| 模型加载 | 首次 2~5s（解压 229MB + 建会话），之后常驻 |
| 解码 | 3~5s 语音 ≈ 0.2~0.5s（CPU 2 线程） |
| 内存 | ONNX Runtime + 模型映射，峰值约 400~600MB（Manifest 开了 `largeHeap`） |
| APK | 内置模型 ≈ 280MB；不内置 ≈ 50MB + 首次下载 229MB |
| 音频体积 | 16k×16bit×单声道 ≈ 32KB/s；120s 上限约 3.8MB（全程内存，不落盘） |

---

## 11. 测试与排查

**无需麦克风的自测**（`handleDebugIntent` 支持 `--es sim <mode>`）：

```bash
# 用 assets/sensevoice/zh.wav 跑一遍识别（不碰麦克风）
adb shell am start -n com.betterddt.mobile/.MainActivity --es sim asrtest

# 只验证「文本注入」链路（需先进入游戏标签）
adb shell am start -n com.betterddt.mobile/.MainActivity --es sim voicefill --es text "你好"
```

结果会 Toast，并在 logcat（tag `BetterDDT`，`[asr]` 前缀）记录耗时与识别文本。

**真机手测**：设置 → 语音设置 → 先「下载语音模型」→ 进游戏 → 点开聊天框 → 按住左下麦克风说话 → 松手。

常见问题：

| 现象 | 原因 / 处理 |
| :--- | :--- |
| “语音模型未下载” | 私有目录无模型且 APK 未内置 → 设置里下载（229MB） |
| “无法开始录音” | 无 `RECORD_AUDIO` 权限 / 麦克风被其他 App 占用 |
| 识别成功但聊天框没字 | 没先点开游戏聊天框（Flash 无键盘焦点）；`injectText` 返回 `no-player` 说明 Ruffle 未加载 |
| 首字丢失 | Flash 输入框刚聚焦时的按键可能被吞；可先发一个无关键或延迟 50~100ms 再注入 |
| 识别很慢 | 首次加载模型；或页面在后台被系统限频（本项目有 PiP 保活/渲染看门狗） |
| 下载中断 | 重新点下载，`.part` 会被清理；校验 <200MB 不会替换正式文件 |

---

## 12. 接入检查清单

- [ ] 16kHz / 单声道 / 16-bit PCM 录音，WAV 头正确
- [ ] 模型来源固定、大小校验 ≥200MB、`.part` 原子替换
- [ ] 识别在后台线程，UI 更新回主线程
- [ ] 不把音频/识别文本写入日志或上报（本项目只记录耗时与“已填入”）
- [ ] Flash 文本注入走 `window` 的 `keydown` 事件，且要求先聚焦聊天框
- [ ] 开启语音时屏蔽系统输入法，避免键盘遮挡
- [ ] 录音有上限与取消路径（上滑取消 / 切标签取消 / onDestroy 释放）
- [ ] 首次加载有「首次加载本地模型…」提示，避免误以为卡死

---

## 13. 已知限制

1. 非流式：必须说完再识别，不能边说边出字。
2. 依赖 Flash 焦点：注入前玩家需点开聊天框；无法完全无感。
3. 逐字 keydown 注入对超长文本（>200 字）会让 Flash 排队处理，建议分段或限制长度。
4. 只提供中文优先模型（SenseVoice 支持多语种，但本项目固定 `language="zh"`）。
5. 模型 229MB，低端机首次加载较慢；可考虑换更小的 SenseVoice 量化版或按需下载。
