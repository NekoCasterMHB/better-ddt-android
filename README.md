# Better DDT Android

弹弹堂（7road / 4399 / 7k7k）第三方安卓客户端。技术路线为 **WebView + 自编译 Ruffle 0.8.0 + 本地 HTTP/WS 网关**，
在手机上直接运行原版 Flash 游戏，支持多开、回合托管、语音输入与战斗 UI 自定义。

<p align="center">
  <img src="docs/images/android-promo.png" alt="弹弹堂网页版 · 手机端" width="420">
</p>

## 下载最新版

**永久链接（始终指向最新版本，不会随版本更新失效）：**

<https://ddt-update.orange-trees.com/android/download/latest>

- 版本检测 / 更新说明：<https://ddt-update.orange-trees.com/android/version>

## 电脑版（Windows）

同系列桌面客户端 **Better DDT Desktop**（C# + CefSharp，多开免手切 / 老板键 / 屏距计算 / 力度帮打）：

| 渠道 | 链接 |
|---|---|
| 固定直链（始终最新，单文件版） | <https://ddt-update.orange-trees.com/latest> |
| GitHub Releases（便携包 / 历史版本） | <https://github.com/NekoCasterMHB/better-ddt-desktop/releases> |
| 项目主页 / 源码 | <https://github.com/NekoCasterMHB/better-ddt-desktop> |

> 早期 HARMAN AIR 方案（ANE 不可用、无法执行运行时字节码 eval）已被证伪并删除；当前主线是 `app-android/` 的 WebView + Ruffle 实现。

## 当前状态（2026-12-05）

- 发版 APK 约 **57MB**（不含 230MB 语音模型，App 内按需下载）；
- 已发布到 Cloudflare R2，版本检测：`https://ddt-update.orange-trees.com/android/version`；
- 主力机型：小米 24122RKC7C（Android 17，横屏 2400×1080），多开 3–4 个账号稳定；
- 游戏画面、点击、键盘输入、聊天、BGM、Socket 登录/战斗均已跑通。

## 目录结构

| 路径 | 说明 |
|---|---|
| `app-android/` | **当前主线**：Java 客户端（MainActivity / GameTab / ProxyServer / Voice / Boss 下单等） |
| `app-android/assets/ruffle/` | 自编译 Ruffle 0.8.0 产物（打过补丁，见下） |
| `app-android/assets/sensevoice/` | SenseVoice 模型 + tokens（模型走 Git LFS） |
| `patches/` | Ruffle 补丁文件与重建步骤 |
| `third_party/ruffle-src/` | 本地 Ruffle 源码（不入库，按 `patches/README.md` 还原） |
| `docs/08-boss-order-integration.md` | Boss 下单/充值接入说明 |
| `tools/` | 构建、发布脚本 |

## 构建与安装

依赖（本机路径写在 `tools/build_app.py` 顶部，可自行调整）：

- JDK 17、Android build-tools 34、Python 3；
- 签名密钥：`tools/debug.keystore`（不入库）；
- 签名密码：`tools/keystore.properties`（内容 `pass=...`，不入库）或环境变量 `BDDT_KS_PASS`。

```bash
python tools/build_app.py
```

产物 `app-android/build/BetterDDT.apk`。安装时 adb 参数请用 Windows 反斜杠路径：

```bat
D:\workspace\_tools\bddt-env\android\platform-tools\adb.exe install -r D:\workspace\better-ddt-android\app-android\build\BetterDDT.apk
```

发版 APK **不内置语音模型**：首次使用语音时在 设置 → 语音设置 里点「下载语音模型」。
源码仓库里 239MB 的 `model.int8.onnx` 使用 **Git LFS** 存储（`.gitattributes`）；
调试打包想内置模型时，`python tools/build_app.py --keep-model`（或 `tools/release.py --keep-model`）。

## 已实现功能

### 账号与多开

- 账号列表：增删改（渠道/账号/密码/区服/备注）；长按弹出「关闭标签页」确认框。
- 区服选择：7road 逐区并发探测（16 并发，连续 8 个无效即停）、4399 官方 JSONP、7k7k 兜底 1–10 区；缓存 12 小时。
- 多开标签：一个账号一个 WebView + Ruffle；左侧卡片切换，长按拖动排序，卡片左侧喇叭图标切换该标签静音。
- 回合检测：监听 `document.title`「轮到你出手了」；按账号配置「切换到本标签」或「发送 P 过回合」。
- 只有当前标签发声；非当前标签静音、暂停渲染，后台由 Java 每 100ms 驱动 `tick_for_background` 保持在线。

### 战斗 UI（可拖动 + 自定义）

- 战斗仪表盘按钮全部渲染在全屏悬浮层，可拖到屏幕任意位置：
  - 返回、快捷出招、飞机（F）、必杀（B）、开火（按住空格蓄力/松开发射）；
  - ▲▼（左侧）、◀▶（游戏区左右两侧）；
  - 仅战斗仪表盘显示，展开出招表时隐藏飞机/必杀/发射/方向键。
- 设置 → 战斗设置 → **战斗UI自定义**：独立编辑页（不需要先开游戏标签）——
  - 左/右工具栏保持游戏内 80dp 宽度，中间居中显示内置战斗截图；
  - 拖动按钮调整位置，支持「保存 / 取消 / 恢复默认 / ＋新增」；
  - 新增按钮为圆形半透明玻璃样式，可设置文字和要发送的按键（单字符，或 Space/Enter/Tab/Esc/方向键/F1–F12）；
  - 自定义按钮层级置顶，仅战斗仪表盘显示；长按自定义按钮可删除。
- 内置按钮默认位置按真实布局几何计算（右栏/左栏/游戏区实际坐标），拖动后按屏幕百分比持久化。

### 出招（图标化）

- 出招不再输入数字，而是点选 1–8 技能图标组合（可重复、最多 10 步）：
  - 点下方图标加入出招框，点框内图标移除；
  - 战斗时快捷出招卡片直接显示技能图标（每行 3 个），点击按 **100ms** 间隔发送对应数字键。
- 图标取自游戏资源 `crazyTank.view.PropNAsset`，与游戏快捷栏一致：

| 键 | 技能 | 图标 |
|---|---|---|
| 1 | 附加两次 | 闪电 +2 |
| 2 | 三叉 | 蓝色 ×3 |
| 3 | 附加一次 | 闪电 +1 |
| 4 | 伤害增益 50% | POW 50% |
| 5 | 伤害增益 40% | POW 40% |
| 6 | 伤害增益 30% | POW 30% |
| 7 | 伤害增益 20% | POW 20% |
| 8 | 伤害增益 10% | POW 10% |

- 每个图标右上角有蓝色描白边数字，1px 浅灰圆角边框；默认内置一条「1-2」出招。

### 语音输入（本地离线 SenseVoice）

- 左下角麦克风：按住说话、松开识别；遮罩内显示「讲话中...」+ 三格信号音量（0–30），上滑 90dp 取消。
- 识别结果直接在遮罩内显示，「发送 / 取消」；发送时先确认/获取 Flash 聊天框焦点，再逐字符注入并回车发送。
- 引擎：sherpa-onnx + SenseVoiceSmall int8（中/英/日/韩/粤，带标点），完全离线；模型就绪后热识别约 144ms。
- 发版包不含模型；设置 → 语音设置里「下载语音模型」后首次识别自动解压到私有目录，可重下/移除。
- 「启用语音输入」与「屏蔽游戏输入法」是两个独立开关：
  - 语音开关只控制麦克风显示与语音识别；
  - 屏蔽输入法开启后点游戏聊天框不弹键盘（适合纯语音），关闭则恢复手动打字。
- 首次启动会提示把省电策略设为「无限制」，避免后台被冻结断线。

### 后台保活（PiP）

- 有游戏标签时，按 Home 自动缩成悬浮小窗继续运行，避免 WebView 被系统冻结导致断线；
  - Android 12+ 用 `setAutoEnterEnabled`，11 及以下在 `onUserLeaveHint` 手动进入；
  - 小窗内隐藏左右侧栏与战斗按钮，只显示游戏画面；退出后恢复。
- 应用设置：切后台自动悬浮小窗、悬浮小窗静音、省电策略（无限制）入口。
- 小窗按游戏画面比例（约 5:3）设置，内容 contain 缩放不裁切；进入/退出后多次强制重算缩放。

### 设置

- 分栏：**战斗设置 / 应用设置 / 语音设置 / Boss下单 / 关于**。
- 所有弹窗统一为 `NiceDialog` 风格：深色圆角卡片、灰色小标题、绿色/灰色按钮；设置弹窗右上角「✕」关闭，宽度 96% 屏宽。
- **战斗设置**：战斗UI自定义（置顶）、蓝牙拍照键发射。
- **应用设置**：悬浮小窗、小窗静音、省电策略。
- **语音设置**：启用语音、屏蔽输入法、语音模型下载/状态、识别测试、文字注入测试。
- **Boss下单**：站点登录/注册、余额、下单、充值（catfk 支付宝收银台）。
- **关于**：版本与实现说明。

### 蓝牙拍照键

- 战斗设置中启用后，按住拍照键 = 按住空格蓄力，松开 = 发射；测试模态框可查看「蓄力中/发射」。
- 支持音量键等常见快门键值，并记录「最近按键码」。

### 其他

- 画面固定 contain：完整显示、左右留黑边，侧栏利用黑边布局。
- 沉浸式全屏、屏幕常亮、固定网关端口 38471（保证 SharedObject / 缓存持久化）。
- 长按游戏画面不再弹 Ruffle 右键菜单；非战斗状态上下滑动 = 鼠标滚轮（轻点/长按/拖拽原样透传给游戏）。
- 启动更新检测：`/android/version`，发现新版本用系统 DownloadManager 下载并拉起安装。

## 性能优化

- **渲染预算**：包装 wasm DPR imports，canvas 后备缓冲 ≈ 屏幕物理像素并封顶 1.5MP。
- **HTTP 缓存**：Ruffle wasm/字体 immutable；`ruffle.js`、`inject.js` 用 rev 参数防旧缓存；游戏资源 max-age=3600。
- **内置字体**：Noto Sans CJK SC（OFL），`deviceFontRenderer: embedded`。
- **后台 tick 不渲染**：Ruffle `tick_for_background` 跳过 `core.render()`，多开切标签不再卡顿。
- **音频**：非当前标签挂起 AudioContext；AVM2 `removeChild/unload` 时递归停止时间轴音频流，修复 BGM 残留。
- 经验：同时在线建议不超过 3–4 个账号；更多会明显吃内存/CPU。

## Ruffle 自编译补丁

`app-android/assets/ruffle/` 是自编译产物，必须使用打过补丁的版本：

1. `ByteArray.uncompress("deflate")` 兼容 zlib 包装（否则 Error #2058）；
2. `socketProxy` 支持通配 host（游戏服域名随区服变化）；
3. Ruffle 0.8 的 `<ruffle-player>` 没有 `element.instance`，额外桥接：
   `ddtEditFocus`（聊天框焦点）、`ddtTickForBackground`（后台 tick）、`ddtAudioSet`（后台音频）；
4. 后台 tick 跳过渲染（见上）。

补丁文件与重建步骤见 `patches/README.md`。

## 发布更新

```bash
python tools/release.py --notes "更新说明"
```

流程：按 60MB 分片调用 Worker 的 `/android/mpu/init|part|complete` 写入 R2
（`better-ddt-releases` 桶，key `android/BetterDDT-android-v<版本>.apk`），
完成后写 `android/meta/latest.json`；脚本最后校验 `/android/version`。
上传 token 从 `--token`、`DDT_UPLOAD_TOKEN` 或 `../DDTDesktop/update-worker/upload_token.txt` 读取。

注意：下载路由只实现 GET，`curl -I` 探测会返回 404；浏览器/DownloadManager 下载正常。

## 调试命令

```bash
adb shell am broadcast -a com.betterddt.SIM --es sim turn           # 模拟轮到非当前标签出手
adb shell am broadcast -a com.betterddt.SIM --es sim togglepass     # 切换托管
adb shell am broadcast -a com.betterddt.SIM --es sim switchturn     # 所有账号改为「切换到本标签」
adb shell am broadcast -a com.betterddt.SIM --es sim battle         # 打开战斗仪表盘
adb shell am broadcast -a com.betterddt.SIM --es sim normal         # 恢复普通工具栏
adb shell am broadcast -a com.betterddt.SIM --es sim movetest       # 保存并播放一条测试出招
adb shell am broadcast -a com.betterddt.SIM --es sim remoteon       # 启用蓝牙遥控（调试）
adb shell am broadcast -a com.betterddt.SIM --es sim fire           # 触发一次开炮
adb shell am broadcast -a com.betterddt.SIM --es sim voicefill --es text "你好"  # 验证文字注入
adb shell am broadcast -a com.betterddt.SIM --es sim asrtest        # 本地识别自测（不用麦克风）
adb shell am broadcast -a com.betterddt.SIM --es sim renderinfo     # canvas/dpr/焦点诊断
adb shell am broadcast -a com.betterddt.SIM --es sim bgtick         # 后台 tick 自测
adb shell am broadcast -a com.betterddt.SIM --es sim pip            # 直接进入悬浮小窗
adb shell am broadcast -a com.betterddt.SIM --es sim battery        # 强制弹省电引导
adb shell am broadcast -a com.betterddt.SIM --es sim batteryreset   # 重置省电引导标记
```

## 已知限制

- 第三方客户端，存在账号风险；请自行评估并遵守游戏服务条款。
- 语音模型 239MB：Git LFS 单版本可用，但多次提交不同模型会累计 LFS 存储/流量。
- 在悬浮小窗点右上角「X」会关闭任务并退出游戏；想继续玩请点小窗回到 App。

## 免责声明

非官方第三方客户端，与游戏运营方无关联。仓库只包含自编译 Ruffle、客户端代码与用户自行提取的图标/模型；
请勿用于商业分发。
