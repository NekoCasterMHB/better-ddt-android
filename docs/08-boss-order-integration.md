# 08 Boss 战下单系统集成指南（登录 → 下单 → 状态）

> 目标：让**其他软件**接入 `boss123.ddt7road.cn`（七道怀旧服 1~3 区）的 Boss 战下单能力。
> 本文所有接口/字段均来自站点实际前端代码与真实请求验证（2026-12），Android 端参考实现见文末对照表。

---

## 0. 基础约定

| 项 | 值 |
|---|---|
| API 前缀 | `https://boss123.ddt7road.cn/api/v1` |
| 鉴权 | `Authorization: Bearer <token>`（登录/注册接口除外） |
| Content-Type | `application/json; charset=utf-8` |
| 错误体 | `{"error":"...","error_code":"..."}` 或 `{"error_code":"...","message":"..."}`，HTTP 4xx/5xx |
| 免登录接口 | `/auth/code`、`/auth/login`、`/auth/register`、`/public/boss-availability`、`/public/registration/quote` |

**重要陷阱**：站点还带 `/5/ /4/ /123` 分区路由，但那是「充值镜像」模式（需要页面注入 `window.__RECHARGE_MIRROR__===true`），当前未启用。`https://boss123.ddt7road.cn/123/api/v1/orders` 会返回 **200 + SPA 的 HTML**，不是接口。认准 `/api/v1`。

响应可能有三种包装，实现方统一做一次解包：

```text
如果 body.data 是对象      → 用 data
否则如果 body.result 是对象 → 用 result
否则如果 body.order 是对象  → 用 order
否则                        → 用 body 本身
```

---

## 1. 登录

### 1.1 发送验证码

```http
POST /api/v1/auth/code
Content-Type: application/json

{"qq_id":"2575525962","purpose":"login"}
```

- `purpose`: `login` 或 `register`（两种用途的验证码不通用）
- 验证码发到该 QQ（站内机器人），6 位数字
- QQ 号规则：`^[1-9][0-9]{4,11}$`

### 1.2 登录换 token

```http
POST /api/v1/auth/login
Content-Type: application/json

{"qq_id":"2575525962","verification_code":"123456"}
```

```json
{ "token": "zmJT5R9VGY-..." }
```

- 失败示例：`401 {"error":"验证码或登录状态无效"}`
- token 建议本地安全存储；网页端存在 `localStorage["ddt-boss-access-token"]`

### 1.3 注册（可选）

```http
POST /api/v1/auth/register
Content-Type: application/json

{
  "qq_id":"2575525962",
  "verification_code":"123456",
  "referral_code":"JG8M9VAFMR",
  "request_id":"uuid"
}
```

- 验证码必须用 `purpose=register` 申请
- `referral_code` 可省略；本 App 固定使用 `JG8M9VAFMR`
- 返回同样带 `token`，注册即登录
- 常见错误：`ACCOUNT_ALREADY_REGISTERED`、`AUTH_QQ_INVALID`、`VERIFICATION_PURPOSE_MISMATCH`、`REFERRAL_BIND_CONFLICT`

### 1.4 token 续期与失效

```http
POST /api/v1/auth/refresh
Authorization: Bearer <旧token>
```

返回新 `token`。建议实现：

- 任意业务接口收到 `401` → 调一次 refresh → 成功则重放原请求
- refresh 也失败 → 清本地 token，回到登录页
- 请求发出时记下「当前 token」，响应回来若本地 token 已变（用户切换账号）→ 丢弃结果

---

## 2. 查询余额 / 价格 / 平台余量

### 2.1 积分余额

```http
GET /api/v1/points
Authorization: Bearer <token>
```

```json
{
  "balance": {
    "available": 380,
    "settled": 380,
    "held": 0,
    "id": 56019,
    "user_id": 215,
    "version": 3
  }
}
```

- `available` 可用积分；若缺省则按 `settled - held` 计算
- `held` = 进行中订单的预占
- 充值成功后 `version` 会递增（乐观锁字段，客户端只读）

积分流水：

```http
GET /api/v1/points/entries?limit=50&offset=0
Authorization: Bearer <token>
```

```json
{
  "items": [
    {"id":23375,"entry_type":"redemption_grant","source_type":"redemption",
     "settled_delta":150,"operation_id":"redemption:2019","created_at":"2026-12-03T03:16:57.651+08:00"}
  ],
  "limit": 50, "offset": 0, "total": 1
}
```

### 2.2 当前单价（下单成本）

```http
GET /api/v1/point-pricing/active
Authorization: Bearer <token>
```

```json
{
  "current_base_price": 40,
  "base_prices": {"workday":40,"weekend":40,"mogold":60},
  "current_context": "workday",
  "promotion_preview": {"estimated_price":40,"estimated_rule":"base","rules":[]}
}
```

- 单次预计消耗 = `promotion_preview.estimated_price ?? current_base_price`
- 实际扣费以订单对象里的 `point_quote` 为准

### 2.3 平台余量（免登录）

```http
GET /api/v1/public/boss-availability
```

```json
{
  "timed_release_quota": {
    "enabled": true, "current_full": false,
    "next_release_at": "2026-12-03T08:00:00+08:00",
    "current_window_index": 0, "current_limit": 351, "occupied": 190
  },
  "admission_mode": "instant_v1",
  "admission_status": "AVAILABLE",
  "available_orders": 5,
  "daily_total": 462, "daily_remaining": 300,
  "system_remaining": 10,
  "service_health": "healthy",
  "supply_state": "READY"
}
```

展示「当前时段余量」的推荐算法（与站点一致）：

```text
state = supply_state（有则直接用）
        ↓ 没有时
        instant_v1: admission_status=AVAILABLE 且 available_orders>0 → READY
                    EXHAUSTED → SOLD_OUT；OFFLINE/health=offline → FAULT；其余 WAITING
        非 instant: capacity_ready 且 system_remaining 为整数时按 authoritative_status 判断

quotaOn   = timed_release_quota.enabled && current_limit/occupied 都是整数
state    = quota.enabled && current_full && state ∉ {SOLD_OUT,FAULT} → WINDOW_FULL
total    = quotaOn ? current_limit : (quota.enabled ? 无 : daily_total)
remaining= state=SOLD_OUT && total 有值 ? 0
         : (total && daily_remaining && quotaOn) ? min(daily_remaining, total-occupied)
         : daily_remaining
percent  = round(remaining / total * 100)
```

UI 阈值建议：`>30%` 绿、`10%~30%` 橙、`<10%` 红。

---

## 3. 下单

### 3.1 创建订单（真实扣积分、真实派号进房）

```http
POST /api/v1/orders
Authorization: Bearer <token>
Content-Type: application/json

{
  "channel_no": 1,
  "room_no": 41,
  "room_password": "",
  "balance_notice_enabled": true,
  "payment_intent": "personal",
  "request_id": "7eb0f200-e274-44a5-9ab2-4ce35fe25c10"
}
```

| 字段 | 说明 |
|---|---|
| `channel_no` | 频道 1~8（站点 UI 固定 1~8） |
| `room_no` | 房间号，正整数（UI 限 1~9999） |
| `room_password` | 无密码传 `""`，不要省字段 |
| `balance_notice_enabled` | 余额不足提醒，一般 `true` |
| `payment_intent` | 固定 `"personal"`（自费）；订阅计费时另带 `billing_preference` |
| `request_id` | **幂等键**，UUID。同一组参数重试必须复用同一个值，参数变了才换新的 |

返回（可能包一层 `order`）：

```json
{
  "id": 22811,
  "order_no": "B26120314002ZLZRI",
  "status": "creating",
  "point_quote": {"base_price":40,"hold_amount":40,"final_capture_amount":null}
}
```

- `id` 用于后续查询/取消
- 下单成功 = 已受理，**不代表已进房**，必须轮询状态
- 重复提交同一 `request_id` 不会重复建单（服务端去重）

### 3.2 订单列表

```http
GET /api/v1/orders?limit=20
Authorization: Bearer <token>
```

返回**数组**（注意不是对象），元素结构同 3.3。

### 3.3 单笔订单状态

```http
GET /api/v1/orders/{id}
Authorization: Bearer <token>
```

```json
{
  "order": {
    "id": 22811,
    "order_no": "B26120314002ZLZRI",
    "channel_no": 1,
    "room_no": 41,
    "status": "succeeded",
    "stage": "exit_room",
    "failure_code": "",
    "failure_reason": "",
    "dungeon_name": null,
    "difficulty": null,
    "protocol_dungeon": {
      "evidence_source": "game_protocol",
      "dungeon_name": "邪神部落",
      "difficulty": "普通"
    },
    "success_dungeon_name": "邪神部落",
    "point_quote": {"base_price":40,"hold_amount":40,"final_capture_amount":40},
    "arrival_deadline_at": "2026-12-03T14:09:59.313+08:00",
    "room_entered_at": "2026-12-03T14:09:01.120+08:00",
    "finished_at": "2026-12-03T14:09:09.381+08:00",
    "created_at": "2026-12-03T14:08:58.873+08:00"
  },
  "attempts": []
}
```

**必须拆 `order` 外层**（否则 `status` 读不到，会把订单误判成“未知结束”）。

### 3.4 取消订单

```http
POST /api/v1/orders/{id}/cancel
Authorization: Bearer <token>
```

返回订单对象（或 `{order}`），关键字段：

```json
{"status":"cancelled","changed":true,"release_state":"released","released_points":40}
```

- 只对「进行中」订单有意义
- 返回 `status` 非 `cancelled` 时表示「暂时无法确认」，应继续查 `GET /orders/{id}`，不要立刻重复取消

### 3.5 状态机

| status | 含义 | 进行中 | 可取消 |
|---|---|---|---|
| `creating` | 处理中（后台受理） | ✅ | ✅ |
| `pending` | 待执行 | ✅ | ✅ |
| `claimed` | 已领取 | ✅ | ✅ |
| `running` | 执行中 | ✅ | ✅ |
| `manual_review` | 待确认（协议待核对） | ✅ | 视情况 |
| `succeeded` | 已成功（副本已打） | ❌ | ❌ |
| `failed` | 失败 | ❌ | ❌ |
| `cancelled` | 已取消 | ❌ | ❌ |
| `system_error` | 系统错误 | ❌ | ❌ |

推荐轮询：**3 秒一次**，直到终态；总时长上限 12 分钟（超时提示用户稍后刷新/看订单列表）。

### 3.6 失败原因（failure_code）常见值

| code | 含义 | 归类 |
|---|---|---|
| `ROOM_NOT_FOUND` | 频道内没找到房间 | 用户 |
| `ROOM_PASSWORD_INVALID` | 房间密码错误 | 用户 |
| `NO_PLAY_SEAT` | 无游戏位 | 用户 |
| `WATCHER_TIMEOUT` | 观战超时 | 用户 |
| `WAIT_OWNER_TIMEOUT` | 等待房主超时 | 用户 |
| `DUNGEON_NOT_SELECTED` | 未选副本 | 用户 |
| `WAIT_DUNGEON_TIMEOUT` | 等待副本超时 | 用户 |
| `ARRIVAL_TIMEOUT` | Boss 号未及时进房（**不扣次数**） | 用户 |
| `BOSS_QUOTA_EXHAUSTED` / `NO_BOSS_QUOTA` | Boss 次数耗尽 | 账号 |
| `VIP_EXPIRED` / `LOGIN_FAILED` / `ACCOUNT_ABNORMAL` | 账号异常 | 账号 |
| `ENTER_ROOM_TIMEOUT` / `CHANNEL_SWITCH_FAILED` | 进房/切频道失败 | 系统 |
| `BOSS_OPEN_FAILED` / `BOSS_RESULT_UNKNOWN` | 开 Boss 失败/结果待确认 | 系统 |
| `TRANSFER_OWNER_FAILED` / `EXIT_ROOM_FAILED` | 转让房主/退房失败 | 系统 |
| `SYSTEM_ERROR` / `WORKER_LEASE_EXPIRED` | 系统错误/执行器租约过期 | 系统 |

展示时优先 `failure_reason`，为空再按上表翻译 `failure_code`。

---

## 4. 完整时序

```mermaid
sequenceDiagram
  participant App
  participant API as boss123 /api/v1

  App->>API: POST /auth/code {qq_id,purpose}
  API-->>App: 验证码发到 QQ
  App->>API: POST /auth/login {qq_id,code}
  API-->>App: {token}
  App->>API: GET /points
  API-->>App: {balance}
  App->>API: GET /point-pricing/active
  API-->>App: {current_base_price}
  App->>API: GET /public/boss-availability
  API-->>App: {余量}
  App->>API: POST /orders {channel_no,room_no,password,request_id}
  API-->>App: {order:{id,order_no,status:"creating"}}
  loop 每 3s
    App->>API: GET /orders/{id}
    API-->>App: {order:{status}}
  end
  API-->>App: status=succeeded/failed/cancelled
```

---

## 5. 最小可用实现（伪代码）

```ts
const BASE = "https://boss123.ddt7road.cn/api/v1";
let token = "";

function unwrap(body: any) {
  return body?.data && typeof body.data === "object" ? body.data
       : body?.result && typeof body.result === "object" ? body.result
       : body?.order && typeof body.order === "object" ? body.order
       : body;
}

async function api(method: string, path: string, body?: any, auth = true) {
  const res = await fetch(BASE + path, {
    method,
    headers: {
      "Content-Type": "application/json",
      ...(auth && token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok) throw Object.assign(new Error(json.error || json.message || res.statusText), { status: res.status, json });
  return unwrap(json);
}

// 1) 登录
await api("POST", "/auth/code", { qq_id: qq, purpose: "login" }, false);
token = (await api("POST", "/auth/login", { qq_id: qq, verification_code: code }, false)).token;

// 2) 查询
const points = await api("GET", "/points");                 // points.balance.available
const price  = await api("GET", "/point-pricing/active");   // price.promotion_preview.estimated_price

// 3) 下单（同一组参数复用 requestId）
const requestId = crypto.randomUUID();
const order = await api("POST", "/orders", {
  channel_no: 1, room_no: 41, room_password: "",
  balance_notice_enabled: true, payment_intent: "personal", request_id: requestId,
});

// 4) 轮询
const ACTIVE = new Set(["creating","pending","claimed","running","manual_review"]);
while (true) {
  const o = await api("GET", `/orders/${order.id}`);  // 已解包 order
  if (!o.status) { await sleep(3000); continue; }
  if (!ACTIVE.has(o.status)) break;
  await sleep(3000);
}

// 5) 取消（仅进行中）
await api("POST", `/orders/${order.id}/cancel`);
```

---

## 6. 其他软件集成的关键注意点

1. **幂等**：`request_id` 只有参数完全一致才能复用；用户改了房号/密码/频道要换新 UUID，否则会拿到旧单。
2. **不要并发下单**：同一账号同时建多单容易触发平台风控；UI 上锁按钮。
3. **积分预占**：下单成功后 `GET /points` 的 `held` 会变大，订单结束后释放/扣减；展示时用 `available`。
4. **房间密码**：明文传，返回里也有 `room_password`；注意日志脱敏。
5. **时间字段**：ISO8601 带 `+08:00`，展示前转本地时区。
6. **401 处理**：先 refresh 再重放；不要直接把用户踢回登录页。
7. **错误文案**：服务端有时返回错误码（如 `ROOM_NOT_FOUND`），有时返回中文；建议「已知码翻译 + 未知原样展示」。
8. **频率**：列表/详情轮询 3s 足够；不要 1s 以下。
9. **副本名**：优先 `protocol_dungeon.dungeon_name + difficulty`，其次 `dungeon_name/difficulty`，最后 `success_dungeon_name`；都没有就留空，不要显示“未知”。
10. **合规**：这是第三方付费代打服务，下单会真实扣积分并由平台账号进房；接入方需自行获得账号授权并遵守平台规则。

---

## 7. 附：充值链路（可选）

> 只支持支付宝。当前生效的是「postpay」流程；本地 `/recharge/checkout` 已停用（503 `CLOUDCAT_UNAVAILABLE`）。

```text
1. GET /api/v1/recharge/products
   → {enabled, postpay_checkout_enabled, shop_token, user_contact,
      postpay_permit, products:[{id:"7road123-1yuan", goods_key, face_value, unit_price_cents}]}
   注意 product.id 是字符串

2. 云猫取支付宝通道
   POST https://catfk.com/shopApi/Shop/getUserChannel  {"token": shop_token}
   Header: Visitorid: <32位hex>
   → [{id:1, name:"支付宝电脑收款", status:1, custom_status:1}]

3. 云猫报价
   POST https://catfk.com/shopApi/Shop/getGoodsPrice
   {"token":shop_token,"goods_key":...,"quantity":1,"channel_id":1,"coupon_code":""}
   → {total_amount:1,...}（单位：元，可能是数字或 "1.00"）

4. 云猫下单
   POST https://catfk.com/shopApi/Pay/order
   {"token":shop_token,"goods_key":...,"quantity":1,"channel_id":1,
    "coupon_code":"","contact":user_contact,"query_password":"<32位随机>",
    "select_cards_ids":[],"extend":{}}
   → {trade_no:"CAT...", payurl:"https://catfk.com/shopApi/Pay/payment?trade_no=..."}

5. 本地登记（未付款）
   POST /api/v1/recharge/paid
   {"trade_no","product_id","channel_id","total_cents","permit":postpay_permit,"unpaid":true}
   → {id:"<UUID 字符串>", state:"processing", expected_points:150, ...}

6. 打开 payurl（浏览器）→ 跳转支付宝官方收银台 excashier，页内点“打开手机支付宝”
   注意：直接用 alipays:// 容器的 url 参数打开会白屏；服务端代提交会 FISHING_RISK，所以浏览器这步省不掉

7. 轮询付款
   POST https://catfk.com/shopApi/Pay/query {"trade_no"}
   code=0/msg="not pay" → 待付款；code=1/msg="success" → 已付款

8. 已付款后确认
   POST /api/v1/recharge/paid （同 5，去掉 unpaid）
   → {id, state:"processing", trade_no}
   GET /api/v1/recharge/intents/{id} 轮询到 state="succeeded"
   （granted_points 即到账积分）
```

状态：`ready/sending/create_unknown/quote_changed/await_pay/closed/processing/succeeded/partial/review/await_account`。

---

## 8. 参考实现（本仓库）

| 能力 | 文件 |
|---|---|
| HTTP / 解包 / 登录 / 下单 / 订单 / 充值 | `app-android/src/com/betterddt/mobile/BossSiteClient.java` |
| 设置页 Boss tab（登录/余额/余量/充值入口） | `app-android/src/com/betterddt/mobile/BossSettingsPanel.java` |
| 下单 + 订单列表模态框（tab、遮罩、取消、轮询） | `app-android/src/com/betterddt/mobile/BossOrderDialog.java` |
| 充值模态框（postpay + 支付宝收银台） | `app-android/src/com/betterddt/mobile/BossRechargeDialog.java` |
| 启动更新检测（同 Worker `/android/*`） | `app-android/src/com/betterddt/mobile/UpdateChecker.java` |

---

## 9. 快速自测清单

- [ ] `GET /public/boss-availability` 能拿到余量与 `timed_release_quota`
- [ ] 登录后 `GET /points` 返回 balance，且 `available` 正常
- [ ] `GET /point-pricing/active` 拿到 `current_base_price`
- [ ] 下单接口带 `request_id`，重复提交同参数返回同一单
- [ ] `GET /orders/{id}` 正确解包 `order`，能看到 `status` 变化
- [ ] 列表接口按数组解析，能显示 `channel_no/room_no/dungeon_name`
- [ ] 取消仅对进行中订单展示，取消后状态变 `cancelled`、积分释放
- [ ] 任何接口 401 时走 refresh 重试，不丢用户操作
