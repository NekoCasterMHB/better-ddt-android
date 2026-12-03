# M0 Spike 验收清单（docs/06）

- [x] 1. HARMAN AIR SDK 空 APK 装机：真机启动显示空屏（2026-11-28，小米 24122RKC7C / Android 17 验证）
- [x] 2. HTTP 客户端：真机拿到 `Check7RoadLogin.ashx` 的 XML 响应（**改用 AS3 裸 Socket**，ANE 在 AIR 51 上不可用）
- [x] 3. AS3 ProtocolService：真机登录返回 `value="true"` + url（已实测：账号登录成功!）
- [x] 4. ddtclientLogin → Default.aspx → PageParser：输出主 SWF URL（Loading.swf?user=&key=&config=...）
- [x] 5. **游戏渲染成功**（架构改为 WebView + 自编译 Ruffle 0.8.0）：加载页 → 主城大厅全渲染，socket 经本地 WS↔TCP 隧道连上 `ddtjd-7road-road.7road.net:9200`，服务器数据（师徒推荐真实玩家名）正常显示
- [x] 6. 触屏映射：点击「同意」关闭游戏内弹窗、关闭师徒推荐窗均生效（canvas 尺寸=stage 1000×600 + CSS transform 缩放后坐标正确）

> 5/6 任一失败且 3 天内无解 → 切方案 C（PC 串流）。

## 环境记录（2026-11-28）

- JDK 17.0.21.1（Temurin）：`D:\workspace\_tools\bddt-env\jdk\`
- Android SDK（platform-tools 37 / platform 34 / build-tools 34）：`D:\workspace\_tools\bddt-env\android\`
- Apache Flex 4.16.1：`D:\workspace\_tools\bddt-env\flex\`
- HARMAN AIR SDK 51.5.1：经 AIR SDK Manager 装至 `D:\workspace\_tools\bddt-env\air\AIRSDK_51.5.1`
- 调试 keystore：`tools\debug.keystore`（alias betterddt / pass betterddt，仅调试用）
- 脚本：`tools\build-and-install.bat`（mxmlc → adt apk-debug → adb install）

## 架构变更（2026-11-30）

AIR 方案在 M0-5 遇到硬阻塞（游戏依赖运行时字节码 eval，AIR Android AOT 无法执行；ANE 亦不可用）。
参考用户提供的「弹弹堂特权服」APK（Capacitor + Ruffle + 本地网桥），架构改为：

- **Android(Java) WebView + 本地网关（127.0.0.1 随机端口）**
  - HTTP 反代：`/p/<scheme>/<host>/<path>`，HTML/XML 绝对 URL 重写 + Ruffle 注入，GBK/UTF-8 严格解码（防破坏二进制/文本）
  - WebSocket↔TCP 隧道：`/ws-tcp?host=&port=`（Ruffle socketProxy 通配补丁）
  - 资源磁盘缓存（12h）
- **自编译 Ruffle 0.8.0**（`third_party/ruffle-src`），两处补丁：
  1. `ByteArray.uncompress("deflate")` 兼容 zlib 包装（Flash 行为）—— `core/src/avm2/bytearray.rs`
  2. socketProxy 支持通配 `host="*"` 并回传目标 host/port —— `web/src/navigator.rs`
- 构建：`python tools/build_app.py`（aapt2 + javac + d8 + zipalign + apksigner，无 Gradle）

## M1 验收（2026-11-30）

- [x] 账号管理：添加/编辑/删除、渠道+区服+备注、每账号托管开关
- [x] 多开标签：两个账号各自 WebView+Ruffle 同时在线（底部标签栏切换）
- [x] 回合检测：`document.title` 命中「轮到你出手了」→ `[turn] signal ...`（与桌面版同原理）
- [x] 自动切标签：非当前标签命中信号时激活该标签（autoSwitch）
- [x] 自动托管：命中信号时向该标签 Ruffle 派发 P 键，日志 `[pass] user -> "ok"`
- [x] 画面缩放：contain/cover/stretch，默认 cover 铺满
- [ ] 真机长时间稳定性（30 分钟挂机）、断线自愈重登（下一步）

## 蓝牙拍照遥控器（M1 附加，2026-11-30）

- [x] 捕获 HID 快门键（音量上/下、回车、空格、耳机键、媒体键、相机键），启用后吞掉音量避免误调
- [x] 两种开炮方式：派发游戏按键（Space/Enter/P）、点击舞台坐标（可校准）
- [x] 设置内：启用开关 / 最近按键码 / 切换方式 / 选按键 / 校准 / 测试一次
- [x] 真机验证：`[fire] key=Space -> "ok"`、`[fire] tap(500,520) -> "ok"`、`[pick] picked (605,402)`

## 区服选择（M1 附加，2026-11-30）

- [x] 添加/编辑账号里「选择区服」按渠道动态拉取（桌面版 ServerList.cs 规则移植）
- [x] 7road/7road经典：登录服逐区探测（假账号，仅判断区号是否存在），真机返回 1–5 区列表
- [x] 4399：`select_server.html` 解析（同正则，PC 校验 1880 条；App 内 HttpURLConnection 跟随 HTTPS 重定向）
- [x] 7k7k：兜底 1–10 区 + 手填
- [x] 12 小时缓存；选择后回填 ID，可继续手改
