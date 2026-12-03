# 04 登录协议移植（AS3 / Kotlin）

> 源头：桌面版 `better-ddt-desktop/src/DDTDesktop/Protocol.cs`（完整逆向 + 实测验证），文档 `docs/protocol.md`。
> Android 版可以**两处实现二选一**：AS3 直连（简单）或 ANE Kotlin（无沙箱限制）。推荐 **ANE Kotlin 实现 HTTP，AS3 只做调用**，原因见文末。

## 端点与 KEY

| 渠道 | 路径 | KEY |
|---|---|---|
| 7road / 7road经典 | `/Check7RoadLogin.ashx` | `DDT_CLIENT_7Road_aIYDUhblcYBSxvlupQVoVPFQLRRCGqAY` |
| 4399 | `/Check4399Login.ashx` | `DDT_CLIENT_4399_MfNnDZiGsFmdSyBXJyxkYZOVDQsPrPJc` |
| 7k7k | `/Check7k7kLogin.ashx` | `DDT_CLIENT_7k7k_qXwgVYThjNoJwwiucEATIuAqZbdyBCtE` |
| 主机 | `ddtgn-login.7road.net`（直连 IP `175.178.119.218` + Host 头） | |

## sign 算法

```
md5hex = MD5_UTF8(username + password + time + KEY)          // 32 位小写
sign   = swap(md5hex, [(3,13),(4,25),(7,19),(10,21),(15,29)]) // 固定位互换
```

Kotlin 参考（与 C# 逐位一致）：

```kotlin
fun computeSign(user: String, pass: String, time: String, key: String): String {
    val md5 = MessageDigest.getInstance("MD5")
        .digest("$user$pass$time$key".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    val l = md5.toCharArray()
    val swaps = arrayOf(3 to 13, 4 to 25, 7 to 19, 10 to 21, 15 to 29)
    for ((a, b) in swaps) { val t = l[a]; l[a] = l[b]; l[b] = t }
    return String(l)
}
```

## 请求

```
GET http://175.178.119.218{path}
Host: ddtgn-login.7road.net
User-Agent: BetterDDTMobile/{version}
    ?username=...&password=...&time={unix秒}&serverid={sid}&sign=...&userkey=
```

- `userkey` 传空（桌面版实测有效）；
- 响应为 XML：`<Result value="true" message="账号登录成功!" url="..."/>`；
- `url` 属性里的 `&amp;` 要还原成 `&`；
- **url 是纯文本指向**（桌面版实测）：请求它得到下一跳 `http://s1000.ddt.7road.net/Default.aspx?user=&key=&rand=&pf=&pfkey=&openkey=...`。

## 服务器列表（Android 侧）

| 渠道 | 数据源 | serverid 规则 | 示例 |
|---|---|---|---|
| 7road | `https://ddt.wan.com/server/index.html` 第 1 组 | `100000 + 区号`（s671 → 100671） | 671区 凛冬争锋 |
| 7road经典 | 同页第 2 组 | `100000 + N`（官网经典版5区 → 100005） | 官网经典版5区 |
| 4399 | `http://web.4399.com/ddt/select_server.html`（`sid="S848"`） | 纯数字 848 | S848 |
| 7k7k | 无公开列表 | 用户手填 | — |

> 缓存 12 小时；解析规则的正则细节见桌面版 `src/DDTDesktop/ServerList.cs`（本文件的 Kotlin 版逐条对照移植）。

## 为什么 HTTP 放 ANE 而不是 AS3

1. `http://175.178.119.218` 是**明文 HTTP + IP 直连**，Android 9+ 默认禁明文（需 `usesCleartextTraffic`，AIR 描述符可开，但 URLRequest 的 Host 头无法自定义——**协议必须伪装 Host**，AIR 的 URLRequest 做不到）；
2. `wan.com` / `4399.com` 的 crossdomain.xml 不会放行任意 SWF 读取，AS3 `URLLoader` 会被沙箱拦；
3. ANE 的 OkHttp 天然支持自定义 Host 头、明文、超时控制。

**结论**：`ProtocolService` 的网络层全部走 ANE `NativeHttpClient`，AS3 侧只保留数据模型与流程编排。

## 测试账号

与桌面版共用（见 `Data/accounts.xml`，勿提交仓库）；M0 验收 = 任一 7road 账号在真机上走通 `登录 → 拿到 Default.aspx → 解析出 SWF 地址`。
