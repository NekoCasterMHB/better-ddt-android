# 06 路线图与验收标准

## M0 — SPIKE（2 周，决定生死）

目标：回答「AIR 在 Android 上能否跑起这个游戏」。

| # | 任务 | 验收 |
|---|---|---|
| 1 | HARMAN AIR SDK 环境搭建 + 空 APK 装机 | 真机启动显示空屏 |
| 2 | ANE NativeHttpClient（OkHttp + 自定义 Host 头） | 能拿到 `Check7RoadLogin.ashx` 的 XML 响应 |
| 3 | AS3 `ProtocolService` 移植 sign/流程 | 真机登录返回 `value="true"` + url |
| 4 | 请求 ddtclientLogin → Default.aspx → PageParser 解析 SWF + flashvars | 输出主 SWF URL 与参数表 |
| 5 | `Loader` 加载主 SWF 全屏渲染 | **游戏画面出现、能听到声音、stage.frameRate ≥ 20** |
| 6 | 触屏 Mouse 映射 | 能用手指完成一次普通攻击 |

**判定**：5、6 任一失败且 3 天内无解 → 切方案 C（PC 串流）。

## M1 — 可用的单账号客户端（4 周）

- 账号管理（Keystore 加密存储、增删改、渠道筛选）
- 登录向导（含真实服务器列表 + 缓存）
- 游戏容器：全屏、黑边缩放、后台静音/暂停、崩溃恢复（重新登录）
- 虚拟按键条（P / 聊天 / 静音）
- **验收**：真机从冷启动到进入游戏 ≤ 30 秒；连续在线 30 分钟不掉线不闪退；能完整打一场副本

## M2 — 体验完善（4 周）

- 瞄准放大镜、力度条手势优化
- 屏距计算悬浮工具（公式版）
- 账号切换抽屉 + 二维码导入导出（与桌面版互传）
- 崩溃/黑屏自愈：Loader 超时 → 自动重新走登录链
- **验收**：非开发机（3 台不同品牌）安装即用；闪退率 < 1%

## M3 — 发布准备（2 周）

- HARMAN runtime 再分发协议落地（或改引导安装运行时）
- 免责声明页 + 首启确认
- GitHub 私有仓库 → 按需公开；Release APK 签名发布
- **验收**：独立第三方按 README 5 分钟内装好并进入游戏

## M4（可选）— 桌面联动

- 方案 C 串流（手机做桌面版的遥控+画面），作为 AIR 覆盖不到的场景兜底。

## CI

- GitHub Actions（windows runner）：`gradle assembleRelease` → `adt -package` → 签名（keystore 走 Actions Secret）→ 上传 artifact / Release；
- 与桌面版仓库互相独立，但 Release notes 保持一致的版本节奏（vX.Y.Z 对齐）。
