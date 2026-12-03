# 02 总体架构

## 技术栈

| 层 | 技术 | 说明 |
|---|---|---|
| 壳 UI | AS3 + [Feathers UI](https://feathersui.com/)（Harman AIR 官方推荐） | 登录、账号管理、设置、悬浮按键 |
| 游戏容器 | AIR `Loader`（AS3） | 加载游戏主 SWF，注入页面参数 |
| 原生扩展 | ANE（Java/Kotlin） | ① 原生 HTTP（绕 AIR 沙箱/crossdomain）② 安全存储（Keystore 加密账号）③ 剪贴板/通知 ④ 可选：保活前台 Service |
| 构建 | Gradle + AIR SDK（`aapt` 打包走 AIR 的 ADT） | CI：GitHub Actions（windows runner 跑 ADT） |

## 模块图

```
┌─────────────────────────────────────────────────┐
│                  BetterDDTMobile (AIR)           │
│                                                  │
│  ┌──────────────┐   ┌────────────────────────┐  │
│  │ 壳 UI (AS3)   │   │ 游戏容器 (AS3)          │  │
│  │  登录/账号/设置│──→│  Loader + 游戏主 SWF    │  │
│  └──────┬───────┘   └───────────┬────────────┘  │
│         │                       │               │
│  ┌──────▼───────────────────────▼────────────┐  │
│  │              共享业务层 (AS3)               │  │
│  │  ProtocolService  ServerListService        │  │
│  │  AccountStore     GameUrlBuilder           │  │
│  └──────┬─────────────────────────────────────┘  │
│         │ ANE 桥                                  │
│  ┌──────▼─────────────────────────────────────┐  │
│  │           NativeBridge.ane (Kotlin)         │  │
│  │  NativeHttpClient  SecureStore  Toast/Notify│  │
│  └─────────────────────────────────────────────┘  │
└─────────────────────────────────────────────────┘
```

## 关键流程：登录 → 进游戏

```
账号存储(Keystore加密) ──┐
                         ▼
选渠道+账号密码 → ProtocolService.login(platform,user,pass,serverId)
                         │ AS3: md5+byteswap 生成 sign（算法见 04）
                         ▼
        GET http://175.178.119.218/Check7RoadLogin.ashx?...（Host 头伪装）
                         ▼
        <Result value="true" url="http://quest1000.ddt.7road.net/ddtclientLogin.ashx?..."/>
                         ▼
        GameUrlBuilder: 请求 url → 302/文本 → s1000.ddt.7road.net/Default.aspx?user=&key=
                         ▼
        PageParser: 抓取 Default.aspx HTML，解析 <object>/<embed> 的 SWF 地址与 flashvars
                         ▼
        GameContainer: Loader.load(swfUrl, flashvars) → 全屏渲染
```

> 桌面版直接把 URL 交给 CEF 渲染整页；Android 上没有整页浏览器（有 Flash 的），所以**必须**做 PageParser 这一步——把页面里的 SWF 和参数抠出来自己喂给 Loader。这是与桌面版最大的架构差异。

## 账号存储

- 不再使用明文 XML：ANE `SecureStore`（Android Keystore AES-GCM）加密后存 `accounts.bin`；
- 兼容导入：桌面版 `accounts.xml` 可通过"导出/导入二维码"迁移（把 JSON 加密成 QR）；
- 字段与桌面版一致：`platform / user / passB64 / serverId / note / lastUsed`。

## 服务器列表

- 复用桌面版规则：`7road → ddt.wan.com 第七大道分组`、`7road经典 → 怀旧版分组`、`4399 → select_server.html`（id 纯数字）、`7k7k → 无列表手填`；
- 解析放 **ANE 原生 HTTP**（wan.com 的 crossdomain 大概率不放行 AIR 的 URLRequest）；
- 缓存 12h（AS3 端 SharedObject 或文件）。

## 多账号策略（Android 取舍）

- 单实例单账号在线；提供 **账号切换抽屉**（保存各账号 gameUrl 快照，切换即重新 login）；
- 快速重登优化：记录上次的 `user/key`（有效期未知，过期自动重新 login）；
- 不做多进程多开；如确有需求 → 系统"应用分身"/ 工作资料（用户侧操作，App 不做）。

## 桌面版能力的取舍

| 桌面能力 | Android 对应 | 说明 |
|---|---|---|
| 多开标签 + 自动切号 | ❌ 单在线 | 移动端场景以单号为主 |
| 回合自动切屏 | → 通知 | 轮到你出手时推通知（解析游戏内事件不可行，退化为心跳/无） |
| 自动过回合（发 P） | ⚠️ AIR 内可向 SWF 派发 KeyboardEvent | 可行性 M1 验证 |
| 变速（DLL 注入） | ❌ 不做 | Android 注入无意义且高风险 |
| 屏距计算器 | ✅ 移植为悬浮工具（纯公式，无识图） | 屏距=屏幕比例换算 |
| 备忘录 | ✅ SharedObject | 同桌面默认内容 |

## 目录规划（实现阶段）

```
better-ddt-android/
├── app/                      # AIR 工程（AS3 + 打包配置）
│   ├── src/                  # AS3 源码
│   │   └── com/betterddt/mobile/
│   │       ├── ui/           # Feathers 视图
│   │       ├── game/         # Loader 容器、输入映射
│   │       ├── protocol/     # 登录协议（移植自 C# Protocol.cs）
│   │       ├── store/        # 账号/设置
│   │       └── util/
│   ├── android/              # ANE 原生工程（Kotlin）
│   └── package/app.xml       # AIR 描述符
├── docs/                     # 本设计文档
└── tools/                    # 构建/调试脚本
```
