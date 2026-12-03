package com.betterddt.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Boss 战下单站（boss123.ddt7road.cn）的最小客户端：
 *  - QQ 号 + 验证码登录换 token（站内 token 存本地，下次直接复用）
 *  - GET /points 查积分余额
 *  - GET /public/boss-availability 查平台放量/余量（免登录）
 *
 * 站点是 Vue SPA，真实 API base 是 /api/v1（/123/api/v1 是 Caddy 的 SPA 回退，别用）。
 * 所有回调都在主线程触发。
 */
public class BossSiteClient
{
    public static final String BASE = "https://boss123.ddt7road.cn/api/v1";
    public static final String SHOP_BASE = "https://catfk.com";

    public interface Result<T>
    {
        void ok(T value);

        void fail(String message, int status);
    }

    public static class Balance
    {
        public long available;
        public long settled;
        public long held;
    }

    /** 平台放量状态（与站点 SupplyStatusCard 的推导逻辑保持一致） */
    public static class Supply
    {
        public String state = "LOADING";
        public String title = "读取中";
        public String desc = "正在读取今日供应情况";
        public String tone = "info";
        public String quantityLabel = "今日余量";
        public String level = "low";
        public boolean showQuantity;
        public Integer total;
        public Integer remaining;
        public int percent;
    }

    private static final String PREFS = "boss_site";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_QQ = "qq";

    private final SharedPreferences prefs;
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    public BossSiteClient(Context ctx)
    {
        prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- 本地 token ----------

    public String token()
    {
        String t = prefs.getString(KEY_TOKEN, null);
        return t == null ? "" : t;
    }

    public boolean hasToken()
    {
        return !token().isEmpty();
    }

    public String qq()
    {
        String s = prefs.getString(KEY_QQ, null);
        return s == null ? "" : s;
    }

    public void saveSession(String token, String qq)
    {
        prefs.edit().putString(KEY_TOKEN, token).putString(KEY_QQ, qq).apply();
    }

    public void clearSession()
    {
        prefs.edit().remove(KEY_TOKEN).apply();
    }

    // ---------- 接口 ----------

    /** 发送验证码到 QQ：purpose = login / register */
    public void sendCode(String qq, final String purpose, final Result<String> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("qq_id", qq);
            body.put("purpose", purpose == null || purpose.isEmpty() ? "login" : purpose);
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                post("/auth/code", null, body);
                done(cb, "sent");
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** QQ 号 + 6 位验证码换 token */
    public void login(final String qq, final String code, final Result<String> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("qq_id", qq);
            body.put("verification_code", code);
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                JSONObject root = post("/auth/login", null, body);
                JSONObject data = unwrap(root);
                String token = str(data, "token");
                if (token.isEmpty())
                {
                    fail(cb, "登录响应里没有 token", 0);
                    return;
                }
                done(cb, token);
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 注册新账号（邀请码随注册请求提交），成功返回 token */
    public void register(final String qq, final String code, final String referral,
                         final Result<String> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("qq_id", qq);
            body.put("verification_code", code);
            body.put("request_id", java.util.UUID.randomUUID().toString());
            if (referral != null && !referral.isEmpty())
            {
                body.put("referral_code", referral);
            }
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                JSONObject root = post("/auth/register", null, body);
                JSONObject data = unwrap(root);
                String token = str(data, "token");
                if (token.isEmpty())
                {
                    fail(cb, "注册响应里没有 token", 0);
                    return;
                }
                done(cb, token);
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** Boss 战下单（真实扣积分、派号进房）：POST /orders，request_id 做幂等 */
    public void createOrder(String token, int channelNo, int roomNo, String password,
                            boolean balanceNotice, String requestId, final Result<JSONObject> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("channel_no", channelNo);
            body.put("room_no", roomNo);
            body.put("room_password", password == null ? "" : password);
            body.put("balance_notice_enabled", balanceNotice);
            body.put("payment_intent", "personal");
            body.put("request_id", requestId == null || requestId.isEmpty()
                ? java.util.UUID.randomUUID().toString() : requestId);
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                done(cb, orderObj(unwrap(post("/orders", token, body))));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 订单列表：GET /orders，返回数组（按时间倒序） */
    public void listOrders(String token, final Result<JSONArray> cb)
    {
        pool.execute(() ->
        {
            try
            {
                String text = requestText("GET", "/orders?limit=20", token, null, false);
                done(cb, new JSONArray(text == null ? "[]" : text));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 单个订单状态：GET /orders/{id}（id 可能是数字或字符串） */
    public void getOrder(String token, String id, final Result<JSONObject> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, orderObj(unwrap(get("/orders/" + id, token))));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 取消订单：POST /orders/{id}/cancel */
    public void cancelOrder(String token, String id, final Result<JSONObject> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, orderObj(unwrap(post("/orders/" + id + "/cancel", token, new JSONObject()))));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    // ---------- 充值（本地站 + 云猫支付宝） ----------

    /** 充值商品目录：{enabled, products:[{id,goods_key,unit_price_cents,face_value}], shop_token, ...} */
    public void fetchCatalog(String token, final Result<JSONObject> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, unwrap(get("/recharge/products", token)));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 当前生效的积分单价（登录后拉取并缓存，给未登录的次数估算用） */
    public void fetchPricing(String token, final Result<JSONObject> cb)
    {
        pool.execute(() ->
        {
            try
            {
                JSONObject root = unwrap(get("/point-pricing/active", token));
                int price = (int) optLong(root, "current_base_price");
                if (price > 0)
                {
                    prefs.edit().putInt("base_price", price).apply();
                }
                done(cb, root);
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    public int basePrice()
    {
        return prefs.getInt("base_price", 0);
    }

    /** 注册赠送积分（公开接口，免登录）：registration_invitee_reward */
    public void fetchRegistrationQuote(final Result<JSONObject> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, unwrap(get("/public/registration/quote", null)));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    public void markNewUser()
    {
        prefs.edit().putBoolean("new_user", true).apply();
    }

    /** 读一次就清掉：注册后只提示一次 */
    public boolean consumeNewUser()
    {
        if (!prefs.getBoolean("new_user", false)) return false;
        prefs.edit().putBoolean("new_user", false).apply();
        return true;
    }

    /** 本地登记/确认付款：POST /recharge/paid，返回充值单（id 是字符串 UUID） */
    public void notifyPaid(String token, String tradeNo, String productId, int channelId,
                           long totalCents, String permit, boolean unpaid,
                           final Result<JSONObject> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("trade_no", tradeNo);
            body.put("product_id", productId);
            body.put("channel_id", channelId);
            body.put("total_cents", totalCents);
            body.put("permit", permit);
            if (unpaid) body.put("unpaid", true);
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                done(cb, unwrap(post("/recharge/paid", token, body)));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 查本地充值单状态（id 为 UUID 字符串） */
    public void getIntent(String token, String intentId, final Result<JSONObject> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, unwrap(get("/recharge/intents/" + intentId, token)));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 云猫付款状态："pending" / "paid" */
    public void shopStatus(String tradeNo, final Result<String> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("trade_no", tradeNo);
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                JSONObject root = request("POST", SHOP_BASE + "/shopApi/Pay/query",
                    null, body, true);
                int code = root.optInt("code", -1);
                String msg = str(root, "msg");
                if (code == 0 && "not pay".equals(msg))
                {
                    done(cb, "pending");
                }
                else if (code == 1 && "success".equals(msg))
                {
                    done(cb, "paid");
                }
                else
                {
                    throw new ApiException(200, msg.isEmpty() ? "付款状态暂未确认" : msg);
                }
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 云猫支付宝通道：[{id, name, status, custom_status}] */
    public void shopChannels(String shopToken, final Result<JSONArray> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("token", shopToken);
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                Object data = shop("/shopApi/Shop/getUserChannel", body);
                if (!(data instanceof JSONArray))
                {
                    throw new ApiException(200, "支付通道无法确认");
                }
                done(cb, (JSONArray) data);
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 云猫报价：金额是元字符串（如 "1.00"），本站 prepareCheckout 要的是分 */
    public void shopPrice(String shopToken, String goodsKey, int channelId,
                          final Result<JSONObject> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("token", shopToken);
            body.put("goods_key", goodsKey);
            body.put("quantity", 1);
            body.put("channel_id", channelId);
            body.put("coupon_code", "");
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                Object data = shop("/shopApi/Shop/getGoodsPrice", body);
                if (!(data instanceof JSONObject))
                {
                    throw new ApiException(200, "报价无法确认");
                }
                done(cb, (JSONObject) data);
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    /** 云猫下单：返回 {trade_no, payurl} */
    public void createShopOrder(String shopToken, String goodsKey, String contact,
                                String queryPassword, int channelId, final Result<JSONObject> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("token", shopToken);
            body.put("goods_key", goodsKey);
            body.put("quantity", 1);
            body.put("channel_id", channelId);
            body.put("coupon_code", "");
            body.put("contact", contact);
            body.put("query_password", queryPassword);
            body.put("select_cards_ids", new JSONArray());
            body.put("extend", new JSONObject());
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                Object data = shop("/shopApi/Pay/order", body);
                if (!(data instanceof JSONObject))
                {
                    throw new ApiException(200, "云猫下单结果无法确认");
                }
                done(cb, (JSONObject) data);
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    private String visitorId()
    {
        String v = prefs.getString("visitor", null);
        if (v == null || !v.matches("[a-f0-9]{32}"))
        {
            v = java.util.UUID.randomUUID().toString().replace("-", "");
            prefs.edit().putString("visitor", v).apply();
        }
        return v;
    }

    public void fetchPoints(String token, final Result<Balance> cb)
    {
        pool.execute(() ->
        {
            try
            {
                JSONObject root = unwrap(get("/points", token));
                JSONObject b = root.optJSONObject("balance");
                if (b == null) b = new JSONObject();
                Balance out = new Balance();
                out.settled = optLong(b, "settled");
                out.held = optLong(b, "held");
                out.available = b.has("available") && !b.isNull("available")
                    ? optLong(b, "available") : out.settled - out.held;
                done(cb, out);
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    public void fetchAvailability(final Result<Supply> cb)
    {
        pool.execute(() ->
        {
            try
            {
                JSONObject root = get("/public/boss-availability", null);
                done(cb, supplyFrom(root));
            }
            catch (ApiException e)
            {
                fail(cb, e.getMessage(), e.status);
            }
            catch (Exception e)
            {
                fail(cb, "网络异常：" + e.getMessage(), 0);
            }
        });
    }

    // ---------- HTTP ----------

    static class ApiException extends Exception
    {
        final int status;

        ApiException(int status, String message)
        {
            super(message);
            this.status = status;
        }
    }

    private JSONObject get(String path, String token) throws Exception
    {
        return request("GET", path, token, null, false);
    }

    private JSONObject post(String path, String token, JSONObject body) throws Exception
    {
        return request("POST", path, token, body, false);
    }

    /** 云猫（catfk.com）商城接口：{code:1,data:...} 包装，无 Bearer，token 放在 body 里 */
    private Object shop(String path, JSONObject body) throws Exception
    {
        JSONObject root = request("POST", SHOP_BASE + path, null, body, true);
        if (root.optInt("code", 0) != 1)
        {
            String msg = str(root, "msg");
            if (msg.isEmpty()) msg = str(root, "message");
            throw new ApiException(200, msg.isEmpty() ? "云猫未返回可确认结果" : msg);
        }
        Object data = root.opt("data");
        if (data == null || data == JSONObject.NULL)
        {
            throw new ApiException(200, "云猫未返回可确认结果");
        }
        return data;
    }

    private JSONObject request(String method, String path, String token, JSONObject body,
                               boolean absolute) throws Exception
    {
        String text = requestText(method, path, token, body, absolute);
        if (text == null || text.trim().isEmpty()) return new JSONObject();
        return new JSONObject(text);
    }

    private String requestText(String method, String path, String token, JSONObject body,
                               boolean absolute) throws Exception
    {
        HttpURLConnection conn = (HttpURLConnection)
            new URL(absolute ? path : BASE + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
        if (absolute)
        {
            // 站点用 visitor id 做买家标识（32 位 hex），本地固定一个即可
            conn.setRequestProperty("Visitorid", visitorId());
        }
        if (token != null && !token.isEmpty())
        {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (body != null)
        {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.close();
        }

        int status = conn.getResponseCode();
        InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = read(is);
        String contentType = conn.getContentType();
        conn.disconnect();

        if (status >= 400)
        {
            String msg = "HTTP " + status;
            try
            {
                JSONObject err = new JSONObject(text);
                String e = str(err, "error");
                if (e.isEmpty()) e = str(err, "message");
                if (!e.isEmpty()) msg = e;
            }
            catch (Exception ignored) {}
            throw new ApiException(status, msg);
        }
        if (contentType != null && contentType.startsWith("text/html"))
        {
            // 命中 SPA 回退页：路径写错时会出现，别当成功
            throw new ApiException(status, "接口路径不存在（返回了网页）");
        }
        return text == null ? "" : text;
    }

    private static String read(InputStream is) throws Exception
    {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 订单接口外层是 {order:{...}, attempts:[...]}，取里面的 order */
    private static JSONObject orderObj(JSONObject root)
    {
        if (root == null) return new JSONObject();
        JSONObject o = root.optJSONObject("order");
        return o != null ? o : root;
    }

    private static JSONObject unwrap(JSONObject root)
    {
        if (root == null) return new JSONObject();
        JSONObject d = root.optJSONObject("data");
        if (d != null) return d;
        JSONObject r = root.optJSONObject("result");
        if (r != null) return r;
        return root;
    }

    private static String str(JSONObject o, String key)
    {
        if (o == null || !o.has(key) || o.isNull(key)) return "";
        String s = o.optString(key, "");
        return "null".equals(s) ? "" : s;
    }

    private static long optLong(JSONObject o, String key)
    {
        Object v = o.opt(key);
        if (v instanceof Number) return ((Number) v).longValue();
        try
        {
            return Long.parseLong(String.valueOf(v));
        }
        catch (Exception e)
        {
            return 0;
        }
    }

    private <T> void done(final Result<T> cb, final T value)
    {
        if (cb == null) return;
        ui.post(() -> cb.ok(value));
    }

    private <T> void fail(final Result<T> cb, final String msg, final int status)
    {
        if (cb == null) return;
        ui.post(() -> cb.fail(msg, status));
    }

    // ---------- 放量状态推导（对照站点 consignment-display 的 g()） ----------

    private static boolean isCount(JSONObject o, String key)
    {
        if (o == null || !o.has(key) || o.isNull(key)) return false;
        Object v = o.opt(key);
        if (!(v instanceof Number)) return false;
        double d = ((Number) v).doubleValue();
        return d >= 0 && d == Math.floor(d) && !Double.isInfinite(d);
    }

    private static int count(JSONObject o, String key)
    {
        return (int) optLong(o, key);
    }

    private static Integer countOrNull(JSONObject o, String key)
    {
        return isCount(o, key) ? Integer.valueOf(count(o, key)) : null;
    }

    private static String deriveState(JSONObject s)
    {
        if ("instant_v1".equals(str(s, "admission_mode")))
        {
            String st = str(s, "admission_status");
            if ("AVAILABLE".equals(st) && isCount(s, "available_orders") && count(s, "available_orders") > 0)
                return "READY";
            if ("EXHAUSTED".equals(st)) return "SOLD_OUT";
            if ("OFFLINE".equals(st) || "offline".equals(str(s, "service_health"))) return "FAULT";
            return "WAITING";
        }
        if (s.optBoolean("capacity_ready") && isCount(s, "system_remaining"))
        {
            String a = str(s, "authoritative_status");
            if ("AVAILABLE".equals(a) && count(s, "system_remaining") > 0) return "READY";
            if ("EXHAUSTED".equals(a) || "DEFICIT".equals(a)) return "SOLD_OUT";
        }
        return "offline".equals(str(s, "service_health")) ? "FAULT" : "WAITING";
    }

    private static void meta(Supply out)
    {
        switch (out.state)
        {
            case "READY":
                out.title = "可立即下单";
                out.desc = "今日还有余量，账号已就绪";
                out.tone = "success";
                break;
            case "WAITING":
                out.title = "正在准备账号";
                out.desc = "今日还有余量，账号上线中或正在服务其他用户，请稍候";
                out.tone = "warning";
                break;
            case "SOLD_OUT":
                out.title = "今日已售罄";
                out.desc = "今日 Boss 次数已全部用完，明天 00:00 恢复";
                out.tone = "info";
                break;
            case "FAULT":
                out.title = "服务暂时异常";
                out.desc = "系统正在恢复，暂时无法下单，请稍后再试";
                out.tone = "danger";
                break;
            case "WINDOW_FULL":
                out.title = "本时段已满";
                out.desc = "当前已放量名额用完，请等待下一批";
                out.tone = "warning";
                break;
            default:
                out.state = "LOADING";
                out.title = "读取中";
                out.desc = "正在读取今日供应情况";
                out.tone = "info";
                break;
        }
    }

    public static Supply supplyFrom(JSONObject s)
    {
        Supply out = new Supply();
        if (s == null)
        {
            meta(out);
            return out;
        }

        String state = str(s, "supply_state");
        if (state.isEmpty()) state = deriveState(s);

        JSONObject quota = s.optJSONObject("timed_release_quota");
        boolean quotaOn = quota != null && quota.optBoolean("enabled");
        boolean quotaCounts = quotaOn && isCount(quota, "current_limit") && isCount(quota, "occupied");
        if (quotaOn && quota.optBoolean("current_full")
            && !"SOLD_OUT".equals(state) && !"FAULT".equals(state))
        {
            state = "WINDOW_FULL";
        }
        out.state = state;

        Integer total = null;
        if (quotaCounts) total = Integer.valueOf(count(quota, "current_limit"));
        else if (!quotaOn) total = countOrNull(s, "daily_total");
        out.total = total;

        Integer dailyRemaining = countOrNull(s, "daily_remaining");
        Integer remaining;
        if ("SOLD_OUT".equals(state) && total != null) remaining = Integer.valueOf(0);
        else if (total != null && dailyRemaining != null && quotaCounts)
            remaining = Integer.valueOf(Math.max(0, Math.min(dailyRemaining, total - count(quota, "occupied"))));
        else remaining = dailyRemaining;
        out.remaining = remaining;

        out.showQuantity = !"FAULT".equals(state) && !"LOADING".equals(state)
            && total != null && remaining != null && (total > 0 || quotaOn);
        out.percent = out.showQuantity && total != null && total > 0
            ? Math.min(100, (int) Math.round(remaining * 100.0 / total)) : 0;
        out.level = out.percent > 50 ? "high" : out.percent > 20 ? "medium" : "low";
        out.quantityLabel = quotaCounts ? "当前已放量余量" : "今日余量";
        meta(out);
        return out;
    }
}
