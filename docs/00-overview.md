# Better DDT Android — 总览

> 弹弹堂安卓客户端（第三方）的设计文档集合。桌面版见 `better-ddt-desktop`（CefSharp 87 壳）。

## 目标

在 Android 上运行弹弹堂（Flash 网页游戏）：

1. 复用桌面版已验证的**多渠道登录协议**（7road / 7road经典 / 4399 / 7k7k）；
2. 在手机上渲染并操作**真实的 Flash 游戏内容**（不是重写游戏，是跑原客户端内容）；
3. 体验达到"能日常挂机 / 打副本"的水平：触屏操作映射、账号管理、保持在线。

## 非目标（明确不做）

- **不重写游戏**：不逆向/重实现战斗协议。战斗数据走 Flash TCP 且加密（桌面端探针已证实登录后不可被动解密），原生重实现成本不可控。
- **不做 iOS**：HARMAN AIR 的 iOS 打包对 Flash 内容限制更严（App Store 政策 + 无 JIT），性价比极低。
- **不做多开**：Android 单实例。多账号 = 账号管理器 + 快速切换（登出/登入），或借助系统"应用分身"。

## 核心结论（详见 01-feasibility）

| 方案 | 可行性 | 结论 |
|---|---|---|
| A. Harman AIR 打包（内置 Flash 引擎） | ✅ 唯一能真跑 Flash 的路径 | **主方案**（M0 先做 2 周 spike 验证） |
| B. Chromium/Ruffle 内嵌 | ❌ C≥88 无 Flash；Ruffle AVM2 跑不动重度 MMO | 否决 |
| C. PC 串流到手机（WebRTC/Moonlight） | ✅ 成本低、画质可控 | **备选方案**，桌面版已有能力可复用 |
| D. 原生重实现游戏协议 | ⚠️ 战斗 TCP 加密未破解 | 否决（无限期搁置） |

## 文档索引

| 文件 | 内容 |
|---|---|
| [01-feasibility.md](01-feasibility.md) | 技术选型与可行性论证 |
| [02-architecture.md](02-architecture.md) | 总体架构与模块划分 |
| [03-air-integration.md](03-air-integration.md) | Harman AIR 集成细节（SDK、SWF 加载、沙箱、触屏） |
| [04-protocol-port.md](04-protocol-port.md) | 登录协议 AS3/Kotlin 移植（含服务器列表） |
| [05-ui-design.md](05-ui-design.md) | 界面与交互（账号、虚拟按键、横竖屏） |
| [06-roadmap.md](06-roadmap.md) | 里程碑与验收标准 |
| [07-risks.md](07-risks.md) | 风险清单与对策 |

## 与桌面版共享的资产

- 登录协议参数（端点、KEY、sign 算法、userkey 传空）——已逆向验证，文档在 `better-ddt-desktop/docs/protocol.md`；
- 服务器列表解析（`ddt.wan.com/server/index.html` 分组、4399 `select_server.html`）；
- 账号数据模型（渠道 + 账号 + 密码 base64 + 区服 + 备注）。

## 法律与合规（先读）

- 游戏 Flash 资源归 7road/4399 等运营方所有，本项目**不打包任何游戏资源**，运行时按登录流程从官方地址加载；
- Flash 引擎由 HARMAN AIR 提供，**分发 APK 前必须与 HARMAN 签订 runtime 再分发协议**，或引导用户自行安装 AIR 运行时；
- 第三方客户端存在封号风险，README 与应用内需显著提示。
