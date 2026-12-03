# Better DDT Android

> 弹弹堂安卓客户端（第三方）——设计阶段项目，暂无代码。

用 HARMAN AIR（内置 Flash 引擎）在 Android 上运行弹弹堂网页游戏内容，复用桌面版 [better-ddt-desktop](https://github.com/NekoCasterMHB/better-ddt-desktop) 已逆向验证的多渠道登录协议。

## 当前状态

**M0 spike 通过（2026-11-30）**：架构已从 HARMAN AIR 切换为 **WebView + 自编译 Ruffle 0.8.0 + 本地网关**，
真机（小米 24122RKC7C / Android 17）已验证：登录 → 解析 → 游戏加载页 → 主城大厅渲染，
Socket 经本地 WebSocket↔TCP 隧道连通游戏服，触屏点击有效。

> AIR 方案被证伪的两点：ANE 在 AIR 51 Android 不可用（jar 不进 dex + FREArray 异常）；
> 游戏依赖运行时字节码 eval（hurlant loader），AIR Android 的 AOT 模型无法执行。
> 详见 `tools/m0-checklist.md` 的「架构变更」一节。

代码入口：`app-android/`（Java 应用）+ `third_party/ruffle-src`（打过补丁的 Ruffle 源码），
构建：`python tools/build_app.py`。

构建前准备（均不入库）：
- 签名密码：创建 `tools/keystore.properties`（内容 `pass=...`），或设置环境变量 `BDDT_KS_PASS`；
- 语音模型：自行下载 SenseVoice Small int8 放到 `app-android/assets/sensevoice/model.int8.onnx`；
- 自编译 Ruffle 产物：`app-android/assets/ruffle/` 已包含在仓库中，重编方法见 `patches/README.md`。

## 已实现功能（M1）

- **账号工作台**：增删改（渠道/账号/密码/区服/备注），长按编辑/删除/托管开关
- **多开标签**：一个账号一个 WebView + Ruffle 实例，底部标签栏切换（长按标签关闭）
- **回合自动切标签**：沿用桌面版原理 —— 监听 `document.title`（出现「轮到你出手了」即命中），
  每标签独立锁存，标题复位后重新武装；切换时不再弹提示
- **自动托管（P 键过回合）**：命中回合信号时向该标签的 Ruffle 派发 `P` 键，不切屏
- **画面缩放**：固定 contain（完整显示，保留左右黑边，游戏区域居中）
- **侧栏布局**：黑边利用 —— 左侧顶部「工作台」+ 账号卡片（卡片左侧喇叭图标显示/切换该标签静音；点击切换 / 长按弹出「关闭」/ 长按后拖动排序，拖动时其它卡片带动画让位），右侧工具栏（回合/语音/设置/静音/战斗设置）；**关闭最后一个账号标签会自动回到工作台**
- **静音**：点账号卡片左侧喇叭图标切换该标签静音，状态持久化；只有当前且未静音的标签发声（右侧栏不再有静音按钮）
- **无弹窗打扰**：所有 Toast 通知已取消（只写 logcat），避免遮挡游戏操作；确认类仍用对话框。
- **回合行为按标签配置**（右侧「回合」按钮）：选择「切换到本标签」或「发送 P（过回合）」，按钮显示当前模式（回合·切 / 回合·P）
- 选「发送P」时静默执行，不再弹通知
- **声音**：只有当前标签有声，其余标签 `player.volume=0` 静音
- **按键派发修复**：Ruffle 的 keydown 监听挂在 `window` 上且要求实例已获焦（`focusin`）。
  shadow DOM 内的 canvas 派发（composed=false）不会冒泡到 window —— 已改为 focus + 补发 focusin + 在 window 上派发。
  真机用 KeySpy 页验证：`#1 keyCode=32 charCode=32`（Space 已到达 AVM2）
- 沉浸式全屏：隐藏状态栏与导航栏（部分 ROM 需在 setContentView 后设置 insets，已兼容）
- **网关固定端口 38471**：之前每次启动换随机端口 → WebView 的 localStorage/SharedObject 按 origin 隔离，
  缓存永远为空，游戏每次登录都提示「开启 Flash 本地存储」；固定端口后缓存可持久化，不再反复提示
- **资源缓存**、软键盘抑制、沉浸全屏、屏幕常亮
- **语音聊天输入**：左侧栏最底部「麦克风图标 + 语音」按钮（非 emoji）长按说话 → 本地离线识别（sherpa-onnx + SenseVoice）→ 弹窗确认后发送到游戏聊天框
  - 按住时按钮变绿，屏幕中央出现遮罩：麦克风图标 + **「讲话中...」三点循环 + 三格信号音量（0–30）** + 「松手发送 · 上滑取消」；上滑超过 90dp 变红「松开取消」，松手丢弃录音。
  - 松开后遮罩不消失：先在遮罩里显示「识别中…」，结果直接显示在同一遮罩内，提供「取消 / 发送」按钮（不再弹独立模态框）。
  - 发送时先检查 Flash 聊天框焦点：没有则先按 Enter 调起，填字发送后再按 Enter 关闭输入框；已聚焦则直接填字发送。
- **设置分栏**：设置对话框分「战斗设置」「语音设置」两个 tab；蓝牙拍照键在战斗设置里
- **战斗仪表盘**：回合开始时右侧栏自动切换 —— 上方自定义出招卡片（逐位 50ms 派发数字键），下方圆形发射键（按住空格蓄力、松开发射）

### 区服选择（按渠道动态获取）

「添加/编辑账号」里点 **选择区服**，按渠道自动拉取真实列表（规则移植自桌面版 `ServerList.cs`）：

| 渠道 | 数据来源 | 结果 |
|---|---|---|
| 7road / 7road经典 | 登录服逐区探测（假账号），**16 并发批探测**，连续 8 个无效即停 | `1区(100001) …`，实测 5 区约 4.3s |
| 4399 | 官方 JSONP：`web.4399.com/games.php?...&game=ddts&jsoncallback=ddtServers`（失败回退 select_server.html） | 单请求约 1.7s 拿到真实列表 |
| 7k7k | 无公开列表 | 兜底 1–10 区，可手填 |

缓存 12 小时；探测中可取消；**选完显示服务器名（如「1区」、「S848 双线…」）而不是数字 ID**，
实际 serverid 隐藏在后台保存；手填仍按 ID 处理。旧账号只有 ID 的，会按缓存自动补齐显示名。

### 语音聊天输入（本地离线 SenseVoice）

左下角麦克风：**按住说话、松开识别**，识别结果在弹窗里预览，点「发送」填入聊天框并回车，点「取消」丢弃。麦克风只在「启用语音输入」时显示。

- **默认识别在手机本地完成**：sherpa-onnx + SenseVoiceSmall int8（中/英/日/韩/粤，带标点），
  完全离线、免费。真机实测：模型就绪后热识别约 **144ms**。
- 模型（239MB）**随 APK 内置**，首次识别时解压到 App 私有目录（APK 约 **283MB**）；
  源码仓库里该模型用 **Git LFS** 存储（见 `.gitattributes`），避免普通 Git 大文件问题。
  设置 → 语音设置 仍保留「重新下载语音模型」，用于模型损坏或想换版本时重新拉取。
  许可证见 `assets/sensevoice/LICENSE`。
- **语音转文字测试**：设置 → 语音设置 → 按住「语音转文字测试」说话，松开后本地识别，结果弹窗显示（不填聊天框，便于验证麦克风/模型）。
- **语音输入总开关**：「启用语音输入」控制左下角麦克风是否显示；关闭后隐藏「屏蔽游戏输入法」开关，并**同时取消输入法屏蔽**（游戏聊天框恢复正常弹键盘，可手动打字）。
- **屏蔽 Ruffle 右键菜单**：`contextMenu:'off'`，长按游戏画面不再弹 Ruffle 菜单。
- **不弹输入法**：设置里「屏蔽游戏输入法」默认开 —— 点游戏聊天框只让 Flash 内部输入框获得焦点，
  Ruffle 影子里那个 `virtual-keyboard` 输入框不再被聚焦，Android 不会拉起软键盘（真机验证 `mInputShown=false`）。
  关掉该开关可恢复手动打字（WebView 已加 `IME_FLAG_NO_EXTRACT_UI | IME_FLAG_NO_FULLSCREEN`，横屏不再弹全屏输入法，改为普通键盘）。
- 文字注入：Ruffle 的 keydown 监听在 `window`，`KeyboardEvent.key` 为单字符时会转成 TextInput，
  所以中文也能逐个字符插入到当前获得焦点的 Flash TextField。
- 录制需要 `RECORD_AUDIO`，首次点「语音」时系统会询问权限。

### 性能优化（参考 DDTMobile）

对比第三方 DDTMobile-Dev（GeckoView + 定制 Ruffle 0.7）后已采纳：

- **渲染预算**：在 wasm imports 层包装 `__wbg_devicePixelRatio_*`，canvas 后备缓冲钳制到「屏幕物理像素」并封顶 1.5MP（本机 2812×1690 → 约 1580×948）。
- **HTTP 缓存**：`/__ruffle/*`、`/__fonts/*` 返回 `max-age=31536000, immutable`；可缓存游戏资源 `max-age=3600`。
  （之前统一 `no-store`，每个标签/每次启动都要重传 15.7MB wasm。）
- **内置字体**：打包 Noto Sans CJK SC（OFL，16MB），`deviceFontRenderer:'embedded'` + `fontSources`；注意 `defaultFonts` 的值必须是数组。
- **执行/缩放**：`maxExecutionDuration:60`、`forceScale:true`、`scale:'showAll'`。
- **音频生命周期**：非当前标签 `AudioContext.suspend()`，切回 `resume()`。
- 调试：`am broadcast ... --es sim renderinfo` 输出 canvas 尺寸 / dpr / 渲染器。
- **Ruffle 音频修复**：AVM2 `Loader.unload`/`removeChild` 时递归停止该子树的时间轴音频流（旧场景 BGM 不再残留），并停掉关联声效。

对方还有、我们暂未移植：audio-transform/流式音频的 Ruffle 补丁（可能同时修 BGM 切换）、直接加载 `DDT_Loading.swf` + audio bootstrap、HTML 内控件（减少 JNI/JS 桥往返）。

### 多开性能与同步

- **非当前标签后台低频 tick**：`webView.onPause()` 冻结渲染/定时器后，Java 侧每 100ms 调用
  `__ddtBgTick()`（Ruffle 的 `tick_for_background`），让游戏逻辑、socket 收包、标题/回合检测继续推进；
  切回标签时直接恢复 rAF，不需要补帧，避免切过去卡一下。
- Ruffle 配置：`logLevel=error`（不再把 info 日志经 JS 桥刷到 logcat）、`quality=low`、`frameRate=30`。
- 同一时刻只有当前标签全速运行；Ruffle 自带的背景 Worker 在 `window.__ddtNativeTick=true` 时关闭，
  避免和原生 tick 双重驱动。
- 调试：`adb shell am broadcast -a com.betterddt.SIM --es sim bgtick`，2 秒后日志
  `[perf] ... bg tick test ok≈19 err=0` 表示后台 tick 生效。
- 经验值：这台机器建议同时在线不超过 3–4 个账号；再多时 wasm 内存和 CPU 会明显吃紧。

### 蓝牙拍照键发射（按住蓄力 / 松开发射）

设置 → **战斗设置** 标签 → 蓝牙拍照键发射：
- **启用蓝牙拍照键**（默认关）。启用后下方出现「测试蓝牙拍照发射」。
- **测试模态框**：打开后按住蓝牙拍照键显示「蓄力中…」，松开显示「发射！」（只显示状态，不派发到游戏）。
- **实战**：蓝牙拍照键等同于空格 —— 按下派发 `keydown Space`（按住蓄力），抬起派发 `keyup Space`（发射）。
  每次按下只派发一次，音量键被吞掉不会调音量。
- 「最近按键码」用于识别你的遥控器键值。

已真机验证（音量键模拟快门）：`[fire] test key=24 down(charge)` / `up(fire)`；
实战链路 `[fire] remote down(charge)` → `[fire] ddt... keydown Space -> "ok"` → `[fire] remote up(fire)` → `keyup Space -> "ok"`。

> 旧的「开炮方式（按键/点击坐标）/派发按键/校准位置」设置项已从界面移除；调试广播 `sim=tapmode|keymode|fire` 仍然可用。

### 战斗仪表盘（回合开始自动出现）

检测到「轮到你出手」且该标签是「切换到本标签」模式时，右侧栏自动切换成战斗仪表盘；
非战斗场景也可以点右侧工具栏的「战斗设置」手动进入。

- **顶部「返回」**：文字按钮，回到普通工具栏。
- **快捷出招（默认收起）**：默认只显示「快捷出招」按钮；点开后展开出招表（＋出招 + 已保存卡片），
  按钮变「收起出招」。点卡片会按 50ms 间隔逐位派发数字键盘事件（`keydown/keypress/keyup`），
  选完自动收起出招表并恢复上下方向键；长按卡片可编辑/删除。默认内置一条出招「12」。
  出招保存在 SharedPreferences（`moves`），重启后仍在。
- **上下方向键**：固定在**左侧栏底部麦克风上方**（▲ 在上、▼ 在下），按住派发 `ArrowUp/Down`、松开发 keyup，按下变蓝灰高亮；出招表展开时隐藏。
- **左栏固定底部**：工作台在顶、账号列表可滚动，▲/▼/麦克风三项固定在底部，账号再多也不会被滚动条挤压。
- **下方圆形「开火」键**：按住 = `keydown Space`（蓄力），松开 = `keyup Space`（发射），和蓝牙拍照键一致。
- **左右方向键**：仪表盘打开时才显示 —— **左边一个 / 右边一个**（68×84dp，靠下、两侧留 24dp，半透明，按下变蓝灰高亮）；按住派发 `ArrowLeft/Right`、松开抬起；非仪表盘状态 GONE。
- **必杀**：开火键上方的 `assets/ui/ultimate_button.png`（POW 徽章图，高 84dp，按下缩小反馈），点击等同发送键盘 `B`（`keydown/keypress/keyup`）。
- **按钮状态**：回合按钮「回合·切」蓝色、「回合·P」绿色；两侧按钮已加大字号，所有按钮带点击涟漪反馈。
- 发射键素材：使用 `app-android/assets/ui/fire_button.png`（「发射」爆破徽章，已裁掉透明边距并居中补方，84dp；图片存在时不再叠加文字）；
  替换同名文件重新打包即可换图，删除则回退为代码绘制的火焰圆环。

调试信号（无需真打一局即可验证）：

```bash
adb shell am broadcast -a com.betterddt.SIM --es sim togglepass   # 切换托管
adb shell am broadcast -a com.betterddt.SIM --es sim turn         # 模拟轮到某个非当前标签出手
adb shell am broadcast -a com.betterddt.SIM --es sim switchturn   # 所有账号改为「切换到本标签」
adb shell am broadcast -a com.betterddt.SIM --es sim battle       # 直接打开战斗仪表盘
adb shell am broadcast -a com.betterddt.SIM --es sim normal       # 恢复普通工具栏
adb shell am broadcast -a com.betterddt.SIM --es sim movetest     # 保存并播放一条 1234 出招
adb shell am broadcast -a com.betterddt.SIM --es sim remoteon     # 启用蓝牙遥控（调试）
adb shell am broadcast -a com.betterddt.SIM --es sim fire         # 触发一次开炮
adb shell am broadcast -a com.betterddt.SIM --es sim pick         # 进入校准取点
adb shell am broadcast -a com.betterddt.SIM --es sim voicefill --es text "你好"   # 验证文字注入（先点聊天框）
adb shell am broadcast -a com.betterddt.SIM --es sim asrtest     # 本地识别自测（assets/sensevoice/zh.wav，不用麦克风）
```

## 文档

| 文件 | 内容 |
|---|---|
| [docs/00-overview.md](docs/00-overview.md) | 目标 / 非目标 / 方案结论 |
| [docs/01-feasibility.md](docs/01-feasibility.md) | 四种技术路线对比 + M0 spike 清单 |
| [docs/02-architecture.md](docs/02-architecture.md) | 架构（AS3 壳 + Loader 游戏容器 + ANE 原生层） |
| [docs/03-air-integration.md](docs/03-air-integration.md) | AIR 集成：SWF 加载管线、沙箱、触屏映射 |
| [docs/04-protocol-port.md](docs/04-protocol-port.md) | 登录协议移植（sign 算法 / 服务器列表） |
| [docs/05-ui-design.md](docs/05-ui-design.md) | 界面与触屏交互 |
| [docs/06-roadmap.md](docs/06-roadmap.md) | M0–M4 里程碑与验收 |
| [docs/07-risks.md](docs/07-risks.md) | 风险清单与合规红线 |
| [docs/08-boss-order-integration.md](docs/08-boss-order-integration.md) | Boss 战下单系统集成指南（登录→下单→状态，供第三方软件接入） |

## 核心结论

- **方案 A（AIR）为主**：Android 上唯一能跑 Flash 的成熟路径；
- **方案 C（PC 串流）为备选**：桌面版加出流 + 手机 Viewer，2 周可 Demo；
- **不做**：Chromium/Ruffle 内嵌（无 Flash / 兼容性不足）、原生重实现协议（战斗 TCP 加密未破解）；
- **不做 iOS / 不做多开 / 不做变速**。

## 免责声明

第三方非官方客户端，与游戏运营方无任何关联，不打包任何游戏资源与 Flash 插件本体；使用第三方客户端存在账号风险，请自行评估。
