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
 * DDT Boss Open API v1 客户端（官方开放接口）。
 *
 *   Base：https://boss.ddt7road.cn/{zone}/api/open/v1，zone ∈ 123 / 4 / 5
 *   公共头：X-Launcher-App: bddt_android；除 send-code/login 外带 Bearer token
 *   Token 只存本机 SharedPreferences，不上传、不打印。
 *
 * 订单轮询建议 1.5~2s，is_terminal=true 后停止。
 */
public class BossSiteClient
{
    public static final String APP = "bddt_android";
    public static final String GATEWAY = "https://boss.ddt7road.cn";
    public static final String[] ZONES = {"123", "4", "5"};

    public static String zoneLabel(String zone)
    {
        if ("4".equals(zone)) return "4 区";
        if ("5".equals(zone)) return "5 区";
        return "1-3 合区";
    }

    public interface Result<T>
    {
        void ok(T value);

        /** code 为服务端 error_code，可能为空 */
        void fail(String message, int status, String code);

        /** 需要错误响应体（如 current_price）时覆盖此方法；默认转给 fail。 */
        default void failDetail(ApiException e)
        {
            fail(e.getMessage(), e.status, e.code);
        }
    }

    public static class ApiException extends Exception
    {
        public final int status;
        public final String code;
        /** 原始错误响应 JSON（可能为空）。 */
        public final String body;
        /** 409 CONSIGNMENT_PRICE_CHANGED 返回的最新代售单价。 */
        public final long currentPrice;

        ApiException(int status, String code, String message)
        {
            this(status, code, message, null);
        }

        ApiException(int status, String code, String message, String body)
        {
            super(message);
            this.status = status;
            this.code = code == null ? "" : code;
            this.body = body;
            long cur = 0;
            if (body != null && !body.trim().isEmpty())
            {
                try { cur = new JSONObject(body).optLong("current_price", 0); }
                catch (Exception ignored) {}
            }
            this.currentPrice = cur;
        }
    }

    public static class Points
    {
        public long settled;
        public long held;
        public long available;
        /** 充值/寄售的付费积分（代售单只能用这部分）。 */
        public long paidAvailable;
        /** 活动赠金（不可用于代售）。 */
        public long giftRemaining;
    }

    public static class Pricing
    {
        public long basePrice;
        public long estimatedPrice;
        public String rule = "";
        public boolean mogold;
    }

    public static class Availability
    {
        public boolean canOrder;
        public int readySlots;
        public String statusText = "";
    }

    /** 平台售罄后的第三方（代售）行情；canOrder 且 lowestPrice>0 才可下代售单。 */
    public static class Consignment
    {
        public boolean canOrder;
        public long lowestPrice;
        public String statusText = "";
    }

    public static class Concurrency
    {
        public int active;
        public int max = 2;
    }

    public static class Links
    {
        public String recharge = "";
        public String transfer = "";
    }

    /** GET /me 聚合信息 */
    public static class Me
    {
        public String zone = "123";
        public String serverName = "";
        public String qq = "";
        public boolean zoneActivated;
        public String referralCode = "";
        public Points points = new Points();
        public Pricing pricing = new Pricing();
        public Availability availability = new Availability();
        public Consignment consignment = new Consignment();
        public Concurrency concurrency = new Concurrency();
        public Links links = new Links();
    }

    /** 订单（详情 / 列表项同构） */
    public static class Order
    {
        public String orderId = "";
        public int channel;
        public int roomNo;
        public String status = "";
        public boolean terminal;
        public boolean canCancel;
        public String stage = "";
        public String stageText = "";
        public String entryChannel = "";
        /** platform / consignment */
        public String fulfillmentSource = "platform";
        /** 代售单每单价格（fulfillment_source=consignment 时有值） */
        public long consignmentPrice;
        public long heldPoints;
        public long settledPoints;
        public String dungeonName = "";
        public String difficulty = "";
        public String failureCode = "";
        public String failureMessage = "";
        public String createdAt = "";
        public String finishedAt = "";
    }

    public static class OrderPage
    {
        public int total;
        public int limit = 20;
        public int offset;
        public java.util.List<Order> items = new java.util.ArrayList<>();
    }

    /** 官网公开余量（非 Open API，用于进度条展示） */
    public static class Supply
    {
        public String state = "LOADING";
        public String title = "读取中";
        public String desc = "";
        public String tone = "info";
        public String level = "low";
        public boolean showQuantity;
        public Integer total;
        public Integer remaining;
        public int percent;
    }

    public static String zoneHost(String zone)
    {
        return "boss" + ("4".equals(zone) || "5".equals(zone) ? zone : "123") + ".ddt7road.cn";
    }

    private static final String PREFS = "boss_site";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_QQ = "qq";
    private static final String KEY_ZONE = "zone";

    private final SharedPreferences prefs;
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    public BossSiteClient(Context ctx)
    {
        prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- 本地会话 ----------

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

    public String zone()
    {
        String z = prefs.getString(KEY_ZONE, "123");
        return ("4".equals(z) || "5".equals(z) || "123".equals(z)) ? z : "123";
    }

    public void setZone(String zone)
    {
        if ("4".equals(zone) || "5".equals(zone) || "123".equals(zone))
        {
            prefs.edit().putString(KEY_ZONE, zone).apply();
        }
    }

    public String baseUrl()
    {
        return GATEWAY + "/" + zone() + "/api/open/v1";
    }

    // ---------- 认证 ----------

    public void sendCode(String qq, final Result<String> cb)
    {
        final JSONObject body = new JSONObject();
        try { body.put("qq_id", qq); } catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                post("/auth/send-code", null, body);
                done(cb, "sent");
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void login(String qq, String code, String referral, final Result<String> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("qq_id", qq);
            body.put("verification_code", code);
            if (referral != null && !referral.isEmpty()) body.put("referral_code", referral);
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                JSONObject root = post("/auth/login", null, body);
                String token = root.optString("token", "");
                if (token.isEmpty()) throw new ApiException(200, "", "登录响应里没有 token");
                done(cb, token);
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void logout(final Result<String> cb)
    {
        final String tk = token();
        pool.execute(() ->
        {
            try
            {
                if (!tk.isEmpty()) post("/auth/logout", tk, new JSONObject());
                done(cb, "ok");
            }
            catch (Exception e)
            {
                // 退出接口失败也清本地
                done(cb, "ok");
            }
        });
    }

    /** 吊销指定 Token（不读写本地状态，避免与重新登录竞争）。 */
    public void revokeToken(final String token)
    {
        if (token == null || token.isEmpty()) return;
        pool.execute(() ->
        {
            try { post("/auth/logout", token, new JSONObject()); }
            catch (Exception ignored) {}
        });
    }

    // ---------- 账户 ----------

    public void fetchMe(String token, final Result<Me> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, parseMe(get("/me", token)));
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    // ---------- 订单 ----------

    public void createOrder(String token, int channel, int roomNo, String password,
                            String requestId, final Result<Order> cb)
    {
        createOrder(token, channel, roomNo, password, requestId, null, 0, cb);
    }

    /**
     * 下单。fulfillmentMode 为 "consignment" 时必须带 expectedPrice（玩家确认的代售单价）；
     * 平台单传 null。
     */
    public void createOrder(String token, int channel, int roomNo, String password,
                            String requestId, String fulfillmentMode, long expectedPrice,
                            final Result<Order> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("channel", channel);
            body.put("room_no", roomNo);
            body.put("room_password", password == null ? "" : password);
            body.put("request_id", requestId);
            if ("consignment".equals(fulfillmentMode))
            {
                body.put("fulfillment_mode", "consignment");
                body.put("expected_price", expectedPrice);
            }
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                done(cb, parseOrder(post("/orders", token, body)));
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void getOrder(String token, String orderId, final Result<Order> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, parseOrder(get("/orders/" + orderId, token)));
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void cancelOrder(String token, String orderId, final Result<Order> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, parseOrder(post("/orders/" + orderId + "/cancel", token, new JSONObject())));
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void listOrders(String token, int limit, int offset, final Result<OrderPage> cb)
    {
        final String path = "/orders?limit=" + limit + "&offset=" + offset;
        pool.execute(() ->
        {
            try
            {
                JSONObject root = get(path, token);
                OrderPage page = new OrderPage();
                page.total = root.optInt("total", 0);
                page.limit = root.optInt("limit", limit);
                page.offset = root.optInt("offset", offset);
                JSONArray arr = root.optJSONArray("items");
                if (arr != null)
                {
                    for (int i = 0; i < arr.length(); i++)
                    {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null) page.items.add(parseOrder(o));
                    }
                }
                done(cb, page);
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    // ---------- 官网公开余量 ----------

    public void fetchPublicAvailability(String zone, final Result<Supply> cb)
    {
        final String url = "https://" + zoneHost(zone) + "/api/v1/public/boss-availability";
        pool.execute(() ->
        {
            try
            {
                JSONObject o = requestUrl(url, null);
                done(cb, parseAvailability(o));
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    private JSONObject requestUrl(String url, String token) throws Exception
    {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("X-Launcher-App", APP);
        if (token != null && !token.isEmpty())
            conn.setRequestProperty("Authorization", "Bearer " + token);
        int status = conn.getResponseCode();
        InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = read(is);
        conn.disconnect();
        if (status >= 400) throw new ApiException(status, "", "HTTP " + status);
        return text == null || text.trim().isEmpty() ? new JSONObject() : new JSONObject(text);
    }

    private static boolean isCount(JSONObject o, String key)
    {
        if (o == null || !o.has(key) || o.isNull(key)) return false;
        Object v = o.opt(key);
        if (!(v instanceof Number)) return false;
        double d = ((Number) v).doubleValue();
        return d >= 0 && d == Math.floor(d) && !Double.isInfinite(d);
    }

    private static Integer countOrNull(JSONObject o, String key)
    {
        return isCount(o, key) ? Integer.valueOf((int) optLong(o, key)) : null;
    }

    private static String deriveState(JSONObject s)
    {
        if ("instant_v1".equals(s.optString("admission_mode", "")))
        {
            String st = s.optString("admission_status", "");
            if ("AVAILABLE".equals(st) && isCount(s, "available_orders")
                && optLong(s, "available_orders") > 0) return "READY";
            if ("EXHAUSTED".equals(st)) return "SOLD_OUT";
            if ("OFFLINE".equals(st) || "offline".equals(s.optString("service_health", "")))
                return "FAULT";
            return "WAITING";
        }
        if (s.optBoolean("capacity_ready", false) && isCount(s, "system_remaining"))
        {
            String a = s.optString("authoritative_status", "");
            if ("AVAILABLE".equals(a) && optLong(s, "system_remaining") > 0) return "READY";
            if ("EXHAUSTED".equals(a) || "DEFICIT".equals(a)) return "SOLD_OUT";
        }
        return "offline".equals(s.optString("service_health", "")) ? "FAULT" : "WAITING";
    }

    private static Supply parseAvailability(JSONObject s)
    {
        Supply out = new Supply();
        if (s == null)
        {
            out.state = "LOADING";
            out.title = "读取中";
            out.tone = "info";
            return out;
        }
        String state = s.optString("supply_state", "");
        if (state.isEmpty()) state = deriveState(s);

        JSONObject q = s.optJSONObject("timed_release_quota");
        boolean quotaOn = q != null && q.optBoolean("enabled", false);
        boolean quotaCounts = quotaOn && isCount(q, "current_limit") && isCount(q, "occupied");
        if (quotaOn && q.optBoolean("current_full", false)
            && !"SOLD_OUT".equals(state) && !"FAULT".equals(state))
        {
            state = "WINDOW_FULL";
        }
        out.state = state;

        Integer total = null;
        if (quotaCounts) total = Integer.valueOf((int) optLong(q, "current_limit"));
        else if (!quotaOn) total = countOrNull(s, "daily_total");
        out.total = total;

        Integer dailyRemaining = countOrNull(s, "daily_remaining");
        Integer remaining;
        if ("SOLD_OUT".equals(state) && total != null) remaining = Integer.valueOf(0);
        else if (total != null && dailyRemaining != null && quotaCounts)
            remaining = Integer.valueOf(Math.max(0,
                Math.min(dailyRemaining, total - (int) optLong(q, "occupied"))));
        else remaining = dailyRemaining;
        out.remaining = remaining;

        out.showQuantity = !"FAULT".equals(state) && !"LOADING".equals(state)
            && total != null && remaining != null && (total > 0 || quotaOn);
        out.percent = out.showQuantity && total != null && total > 0
            ? Math.min(100, (int) Math.round(remaining * 100.0 / total)) : 0;
        out.level = out.percent > 30 ? "high" : out.percent >= 10 ? "medium" : "low";

        switch (state)
        {
            case "READY": out.title = "可下单"; out.tone = "success"; break;
            case "WAITING": out.title = "等待放量"; out.tone = "warning"; break;
            case "WINDOW_FULL": out.title = "本时段已满"; out.tone = "warning"; break;
            case "SOLD_OUT": out.title = "今日已售罄"; out.tone = "info"; break;
            case "FAULT": out.title = "服务异常"; out.tone = "danger"; break;
            default: out.title = "读取中"; out.tone = "info"; break;
        }
        out.desc = s.optString("status_text", "");
        return out;
    }

    // ---------- 解析 ----------

    private static Me parseMe(JSONObject o)
    {
        Me m = new Me();
        m.zone = o.optString("zone", "");
        m.serverName = o.optString("server_name", "");
        m.qq = o.optString("qq_id", "");
        m.zoneActivated = o.optBoolean("zone_activated", false);
        m.referralCode = o.optString("referral_code", "");

        JSONObject p = o.optJSONObject("points");
        if (p != null)
        {
            m.points.settled = optLong(p, "settled");
            m.points.held = optLong(p, "held");
            m.points.available = optLong(p, "available");
            m.points.paidAvailable = p.has("paid_available")
                ? optLong(p, "paid_available") : m.points.available;
            m.points.giftRemaining = optLong(p, "gift_remaining");
        }
        JSONObject pr = o.optJSONObject("pricing");
        if (pr != null)
        {
            m.pricing.basePrice = optLong(pr, "base_price");
            m.pricing.estimatedPrice = optLong(pr, "estimated_price");
            m.pricing.rule = pr.optString("estimated_rule", "");
            m.pricing.mogold = pr.optBoolean("is_mogold", false);
        }
        JSONObject av = o.optJSONObject("availability");
        if (av != null)
        {
            m.availability.canOrder = av.optBoolean("can_order", false);
            m.availability.readySlots = av.optInt("ready_slots", 0);
            m.availability.statusText = av.optString("status_text", "");
        }
        JSONObject cons = o.optJSONObject("consignment");
        if (cons != null)
        {
            m.consignment.canOrder = cons.optBoolean("can_order", false);
            m.consignment.lowestPrice = optLong(cons, "lowest_price");
            m.consignment.statusText = cons.optString("status_text", "");
        }
        JSONObject cc = o.optJSONObject("concurrency");
        if (cc != null)
        {
            m.concurrency.active = cc.optInt("active_launcher_orders", 0);
            m.concurrency.max = cc.optInt("max_launcher_orders", 2);
        }
        JSONObject lk = o.optJSONObject("links");
        if (lk != null)
        {
            m.links.recharge = lk.optString("recharge_url", "");
            m.links.transfer = lk.optString("transfer_url", "");
        }
        return m;
    }

    private static Order parseOrder(JSONObject o)
    {
        Order r = new Order();
        r.orderId = o.optString("order_id", String.valueOf(o.optLong("order_id", 0)));
        r.channel = o.optInt("channel", 0);
        r.roomNo = o.optInt("room_no", 0);
        r.status = o.optString("status", "");
        r.terminal = o.optBoolean("is_terminal", false);
        r.canCancel = o.optBoolean("can_cancel", false);
        r.stage = o.optString("stage", "");
        r.stageText = o.optString("stage_text", "");
        r.entryChannel = o.optString("entry_channel", "");
        r.fulfillmentSource = o.optString("fulfillment_source", "platform");
        r.consignmentPrice = optLong(o, "consignment_price");
        r.heldPoints = optLong(o, "held_points");
        r.settledPoints = optLong(o, "settled_points");
        r.dungeonName = o.optString("dungeon_name", "");
        r.difficulty = o.optString("difficulty", "");
        r.failureCode = o.optString("failure_code", "");
        r.failureMessage = o.optString("failure_message", "");
        r.createdAt = o.optString("created_at", "");
        r.finishedAt = o.optString("finished_at", "");
        return r;
    }

    private static long optLong(JSONObject o, String key)
    {
        Object v = o.opt(key);
        if (v instanceof Number) return ((Number) v).longValue();
        try { return Long.parseLong(String.valueOf(v)); }
        catch (Exception e) { return 0; }
    }

    // ---------- HTTP ----------

    private JSONObject get(String path, String token) throws Exception
    {
        return request("GET", path, token, null);
    }

    private JSONObject post(String path, String token, JSONObject body) throws Exception
    {
        return request("POST", path, token, body);
    }

    private JSONObject request(String method, String path, String token, JSONObject body)
        throws Exception
    {
        HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl() + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("X-Launcher-App", APP);
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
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
            String code = "";
            try
            {
                JSONObject err = new JSONObject(text);
                code = err.optString("error_code", "");
                String m = err.optString("message", "");
                if (m.isEmpty()) m = err.optString("error", "");
                if (!m.isEmpty()) msg = m;
            }
            catch (Exception ignored) {}
            throw new ApiException(status, code, msg, text);
        }
        if (contentType != null && contentType.startsWith("text/html"))
        {
            throw new ApiException(status, "", "接口路径不存在（返回了网页）");
        }
        if (text == null || text.trim().isEmpty()) return new JSONObject();
        return new JSONObject(text);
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

    private <T> void done(final Result<T> cb, final T value)
    {
        if (cb == null) return;
        ui.post(() -> cb.ok(value));
    }

    private <T> void fail(final Result<T> cb, final ApiException e)
    {
        if (cb == null) return;
        ui.post(() -> cb.failDetail(e));
    }

    private <T> void fail(final Result<T> cb, final String msg, final int status, final String code)
    {
        if (cb == null) return;
        ui.post(() -> cb.fail(msg, status, code));
    }
}
