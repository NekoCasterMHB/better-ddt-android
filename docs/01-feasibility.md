# 01 可行性论证

## 前提事实（桌面项目已实测）

1. 最后一个支持 PPAPI Flash 的 Chromium = **87**；Chromium ≥88 无 Flash；**Android 上从来不存在 PPAPI Flash**。
2. NW.js / Electron（含 C87）无法在 webview 里放行 Flash（内容设置剥离 + webview 分区不读例外），CEF 的 `OnBeforePluginLoad` 钩子在 Android 上也没有对应实现。
3. 弹弹堂战斗数据走 **Flash TCP，且加密**；登录后抓包无法被动解密 → 原生重实现战斗协议不可行（除非投入大量逆向）。
4. Ruffle（WASM Flash 模拟器）：AVM2/AS3 支持不完整，跑不动这类重度网游（桌面项目已评估）。
5. AIR（HARMAN 维护）：运行时**自带 Flash 引擎**，支持 Android 打包（APK 内嵌运行时），是唯一能在 Android 上跑 AS3 内容的成熟方案。

## 方案对比

### 方案 A：Harman AIR（主方案）

把游戏 SWF 用 AIR 的 `Loader` 加载进 AIR 应用，壳（登录/账号/设置）也用 AIR 技术栈（AS3 + Feathers UI 或 Flex），原生能力（HTTP、存储、分享）走 ANE（Java/Kotlin）。

- ✅ Flash 引擎内置，无插件策略问题
- ✅ 与桌面版共享"登录协议 + 服务器列表解析"的业务逻辑（需 AS3/Kotlin 重写一遍，量不大）
- ✅ 官方维护的签名运行时，不会被杀软当 dropper
- ⚠️ **分发需要 HARMAN runtime 再分发协议**（谈判/审核周期）
- ⚠️ 性能：AIR 的 Flash 渲染在 Android 走 GPU(Stage3D) 或软件回退，重度场景需实测
- ⚠️ 触屏适配工作量：游戏是纯鼠标交互

### 方案 B：Chromium/Ruffle 内嵌（否决）

- Android System WebView 基于 Chromium ≥88，无 Flash；
- Ruffle WASM：AVM2 兼容性不足（Socket 类、LoadVars、加密、音视频编解码），重度 MMO 必挂；
- 结论：不可行。

### 方案 C：PC 串流（备选方案）

手机端只做"遥控器 + 串流客户端"：游戏仍在 PC 桌面版里跑，画面经 WebRTC/Moonlight 推到手机，触屏事件回传。

- ✅ 复用桌面版 100% 能力（多开、变速、工具面板都在）
- ✅ 1–2 周可出 Demo（桌面版加一个 WebRTC/RTSP 出流 + 手机端 Viewer）
- ❌ 依赖 PC 在线；移动网络延迟；不是"真安卓版"

**定位**：方案 A 交付前的过渡产品；若 A 的 spike 失败，C 就是正式方案。

### 方案 D：原生重实现（否决）

战斗 TCP 加密未破解，逆向成本不可控；游戏更新会反复打破逆向成果。搁置。

## M0 Spike 清单（方案 A 的两周验证）

必须拿到以下答案才继续投入：

1. HARMAN AIR SDK（最新版）能否在 Android 12/13/14 真机上加载并渲染**远程 HTTPS 的 AS3 SWF**（`Loader` + `URLRequest`，注意 crossdomain.xml）？
2. 目标游戏主 SWF（从 Default.aspx 页面解析出的地址）能否在 AIR 沙箱里跑起来？声音？FPS（`stage.frameRate` 实测）？
3. `URLLoader` 访问 `ddtgn-login.7road.net`（HTTP、自定义 UA）是否被 AIR 安全策略拦截？若拦，ANE 原生 HTTP 是否绕过？
4. Socket 权限：Flash 内容的 `XMLSocket/Socket`（战斗连接）在 AIR Android 是否放行？
5. 触屏 Mouse 事件映射是否完整（尤其拖拽瞄准、双击）？
6. APK 体积与内存占用（游戏 + 运行时）。

## Spike 失败判定

任一硬伤（SWF 跑不起来 / 无声 / FPS < 15 / Socket 被禁且无解）→ 切方案 C。
