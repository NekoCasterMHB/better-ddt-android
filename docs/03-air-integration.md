# 03 Harman AIR 集成细节

## SDK 与版本

- **AIR SDK**：HARMAN 最新稳定版（33.x+，内置 Flash 引擎的最后一个大版本线）；
- **IDE**：命令行 `adt`/`acompc` 为主（CI 友好），本地可配 VS Code + ActionScript & MXML 扩展（moonshine 可选）；
- **打包**：`adt -package -target apk-sign ...`（APK 签名 keystore 自管）；分发前确认与 HARMAN 的 runtime 再分发协议已生效。

## 应用描述符（app.xml）要点

```xml
<android>
  <manifestAdditions><![CDATA[
    <manifest android:installLocation="auto">
      <!-- 游戏走 TCP，必须 INTERNET；明文 HTTP（ddtgn-login.7road.net）需要 cleartextTrafficPermitted -->
      <uses-permission android:name="android.permission.INTERNET"/>
      <application android:usesCleartextTraffic="true"/>
      <!-- 保持前台可玩：不加 WAKE_LOCK，靠用户会话 -->
      <supports-screens android:xlargeScreens="true" android:largeScreens="true"/>
    </manifest>
  ]]></manifestAdditions>
</android>
<initialWindow>
  <aspectRatio>landscape</aspectRatio>          <!-- 游戏是横向 1000x600 -->
  <renderMode>direct</renderMode>               <!-- Stage3D/GPU 渲染 -->
  <softKeyboardBehavior>none</softKeyboardBehavior>
</initialWindow>
```

## 游戏加载管线（关键难点）

### 1) 从登录响应到 SWF

桌面版把 `Default.aspx?user=&key=` 整页交给 CEF。AIR 没有 Flash 浏览器，要拆三步：

1. `NativeHttpClient.get(ddtclientLoginUrl)` → 返回 `http://s1000.ddt.7road.net/Default.aspx?user=&key=&rand=...`（桌面版实测：该接口返回纯文本 URL）；
2. `NativeHttpClient.get(Default.aspx)` → HTML 文本；
3. **PageParser（AS3 正则）**：从 HTML 提取
   - 主 SWF 地址（`<embed src=...>` / `<object data=...>`，可能是相对路径 → 拼 host）
   - `flashvars`（`user / key / rand / pf / pfkey / openkey / iopenid / invkey / itime` 等，桌面版登录响应里已见过这些名字）
   - 版本参数（`?v=xxx` 之类，资源加载要用）
4. `Loader.load(new URLRequest(swfUrl), loaderContext)`，`loaderContext.parameters = flashvars`；
5. 处理主 SWF 再加载子模块（UI、资源、场景）——AIR 下相对路径基于 `Loader.url`，一般自动成立；跨域资源需目标站 crossdomain.xml 允许，否则用 ANE 代理下载 + `Loader.loadBytes`。

### 2) 安全沙箱

- 远程 SWF 在 AIR 里默认运行在 `ApplicationDomain.currentDomain` 之外的隔离域；
- 优先尝试 `new LoaderContext(true, ApplicationDomain.currentDomain)`（合并域，跨域策略允许时）；
- 失败再回退 `allowLoad` 默认行为 + 事件桥接；
- **不要**把远程 SWF 提权到 AIR 应用沙箱（`allowCodeImport` 慎用，仅当游戏必须 `stage` 全权访问时，且加载源固定为官方域名）。

### 3) 输入映射

游戏是鼠标逻辑（按下→拖拽瞄准→松开发射、双击、右键菜单）：

```
Touch BEGIN  → MouseDown(stageX, stageY)
Touch MOVE   → MouseMove（瞄准线随手指）
Touch END    → MouseUp
双指点按      → 右键（弹出游戏菜单）
```

- 通过 `stage` 派发 `MouseEvent`（`MouseEvent(MouseEvent.MOUSE_DOWN, true, false, localX, localY)`）注入到游戏 SWF 的显示层；
- 精确瞄准：**大拇指偏移模式**（按下后出现放大镜/十字准星，手指拖动微调，松开才发射）——桌面屏距计算器的点选逻辑可移植；
- 键盘需求（P=回合跳过、聊天）：悬浮虚拟按键条，派发 `KeyboardEvent(KEY_DOWN/UP, charCode)`。

### 4) 音频与性能

- `renderMode=direct` 走 GPU；若游戏用大量 `BitmapData` 拼合，实测 fps 再决定是否 `gpu`/`cpu` 回退；
- 目标：中端机（骁龙 7 系）≥ 25fps；
- 后台切出（`deactivate`）自动静音 + 暂停渲染（省电），回前台恢复——对应桌面版的"非活跃标签静音"。

## ANE（NativeBridge）接口草案

```kotlin
// NativeHttpClient.ane
fun request(url: String, headers: Map<String, String>): String   // 同步线程内回调 dispatch
// SecureStore.ane
fun save(key: String, blob: ByteArray)
fun load(key: String): ByteArray?
// Misc.ane
fun toast(msg: String)
fun notify(title: String, body: String)   // 回合提醒
fun vibrate(ms: Int)
```

> ANE 与 AS3 的数据交换只走 String/ByteArray，避免类型桥接坑。

## 调试

- AIR Debug Launcher（ADL）不支持 Flash 游戏的完整 Android 行为 → 直接真机 + `adt -installApp`；
- 日志：ANE 侧 `Log.i("BetterDDT")` + AS3 侧写文件（`File.documentsDirectory`），桌面版 `title_tab*.log` 的习惯延续；
- 游戏崩溃/黑屏排查：先看 SWF 是否被沙箱静默拦截（`Loader IOErrorEvent`）。
