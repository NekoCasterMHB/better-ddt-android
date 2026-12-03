# 07 风险清单

| # | 风险 | 概率 | 影响 | 对策 |
|---|---|---|---|---|
| 1 | **HARMAN 授权**：分发内嵌 AIR 运行时的 APK 需再分发协议；谈判无果 | 中 | 高 | M0 同步启动商务接触；备选=引导用户自装 AIR 运行时；终极备选=切方案 C（PC 串流，无授权问题） |
| 2 | **Flash 内容被沙箱拦截**：crossdomain 不放行，子 SWF/资源加载失败 | 高 | 高 | ANE 代理下载 + `loadBytes`；把官方域名清单硬编码进策略文件 `Security.loadPolicyFile` |
| 3 | **性能不达标**（FPS < 20） | 中 | 高 | renderMode direct/gpu/cpu 三档实测；降级方案：关特效、减粒子（如游戏允许）；仍不行 → 方案 C |
| 4 | **Socket 战斗连接**在 AIR Android 被禁 | 低 | 高 | AIR 支持 `Socket`（需 manifest 权限），预期可行；M0 第 4 项验证 |
| 5 | **明文 HTTP + IP 直连被 Android 9+ 禁** | 中 | 中 | `usesCleartextTraffic=true` + networkSecurityConfig 白名单 IP |
| 6 | **官方页面结构变化**（Default.aspx / flashvars 改名） | 中 | 中 | PageParser 做成可热更新的规则表（JSON 随版本下发） |
| 7 | **游戏封号**：第三方客户端特征（UA、无 Flash 版本指纹） | 低 | 高 | UA 伪装成官方登录器；不做变速等高危功能（Android 版默认不带）；免责声明 |
| 8 | **杀软/应用市场误报**（AIR 打包 APK 曾有历史误报） | 中 | 中 | 官方签名；分发走 GitHub Release + 自有站点，不上架商店 |
| 9 | **HARMAN AIR 停止维护**（Flash 生态持续萎缩） | 低 | 中 | 方案 C 兜底；桌面版长期可用 |
| 10 | **触屏操作精度**（弹道瞄准在手机上太难） | 中 | 中 | 瞄准放大镜 + 屏距工具；必要时加"力度记忆/上次力度"辅助（需评估公平性边界） |
| 11 | **内存不足**（游戏 SWF + 运行时，低端机 OOM） | 中 | 中 | `largeHeap=true`；资源加载用 `loadBytes` 及时 unload；最低支持机型写进 README（建议 4GB RAM 起） |
| 12 | **账号安全**：手机端存储密码 | — | 高 | Keystore AES-GCM 加密；不落明文；提供"不记住密码"模式 |

## 合规红线（不做的事）

- 不打包/再分发任何游戏资源与 Flash 插件本体；
- 不做变速、自动瞄准等破坏公平性的功能（Android 版定位"能玩"，不是"外挂"）；
- 不上架 Google Play 等商店（避免下架纠纷），仅 GitHub Release 分发；
- 仓库不含任何账号数据、明文密码、测试账号。
