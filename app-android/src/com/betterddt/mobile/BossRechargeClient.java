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
 * 站内充值（官网 /api/v1 + 云猫 catfk 支付宝）——与 Open API 独立的一套会话。
 *
 * 目的：让 App 内可以「选面额 → 下单 → 调起支付宝收银台」，充值到当前所选区服的官方站点。
 * 登录走官网 QQ 邮箱验证码（/auth/code + /auth/login），token 按区服分别保存在本机。
 *
 * 流程（2026-12-03 实机验证过）：
 *  GET /recharge/products（带官网 token）→ shop_token / postpay_permit / products / user_contact
 *  云猫 getGoodsPrice 报价 → 云猫 Pay/order 下单 → 官网 /recharge/paid(unpaid) 登记
 *  打开 payurl（支付宝官方收银台）→ 轮询云猫 Pay/query → 付款后 /recharge/paid 确认
 *  轮询 GET /recharge/intents/{id} 直到 succeeded
 */
public class BossRechargeClient
{
    public static final String SHOP_BASE = "https://catfk.com";

    public interface Result<T>
    {
        void ok(T value);

        void fail(String message, int status, String code);
    }

    public static class Wrap
    {
        public int status;
        public String code = "";
        public String message = "";
        public JSONObject body;
    }

    private static final String PREFS = "boss_recharge";

    private final SharedPreferences prefs;
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    public BossRechargeClient(Context ctx)
    {
        prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- 会话（按区服） ----------

    public String token(String zone)
    {
        String t = prefs.getString("token_" + zone, null);
        return t == null ? "" : t;
    }

    public boolean hasToken(String zone)
    {
        return !token(zone).isEmpty();
    }

    public String qq(String zone)
    {
        String s = prefs.getString("qq_" + zone, null);
        return s == null ? "" : s;
    }

    public void saveSession(String zone, String token, String qq)
    {
        prefs.edit().putString("token_" + zone, token).putString("qq_" + zone, qq).apply();
    }

    public void clearSession(String zone)
    {
        prefs.edit().remove("token_" + zone).apply();
    }

    public String base(String zone)
    {
        return "https://" + BossSiteClient.zoneHost(zone) + "/api/v1";
    }

    // ---------- 官网登录 ----------

    public void sendCode(String zone, String qq, final Result<String> cb)
    {
        final JSONObject body = new JSONObject();
        try
        {
            body.put("qq_id", qq);
            body.put("purpose", "login");
        }
        catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                site("POST", zone, "/auth/code", null, body);
                done(cb, "sent");
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void login(String zone, String qq, String code, final Result<String> cb)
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
                JSONObject root = site("POST", zone, "/auth/login", null, body);
                JSONObject data = unwrap(root);
                String token = data.optString("token", "");
                if (token.isEmpty()) throw new ApiException(200, "", "登录响应里没有 token");
                done(cb, token);
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    // ---------- 官网充值 ----------

    public void fetchCatalog(String zone, String token, final Result<JSONObject> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, unwrap(site("GET", zone, "/recharge/products", token, null)));
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void notifyPaid(String zone, String token, String tradeNo, String productId,
                           int channelId, long totalCents, String permit, boolean unpaid,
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
                done(cb, unwrap(site("POST", zone, "/recharge/paid", token, body)));
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void getIntent(String zone, String token, String intentId, final Result<JSONObject> cb)
    {
        pool.execute(() ->
        {
            try
            {
                done(cb, unwrap(site("GET", zone, "/recharge/intents/" + intentId, token, null)));
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    // ---------- 云猫 ----------

    public void shopChannels(String shopToken, final Result<JSONArray> cb)
    {
        final JSONObject body = new JSONObject();
        try { body.put("token", shopToken); } catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                Object data = shop("/shopApi/Shop/getUserChannel", body);
                if (!(data instanceof JSONArray)) throw new ApiException(200, "", "支付通道无法确认");
                done(cb, (JSONArray) data);
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void shopPrice(String shopToken, String goodsKey, int channelId, final Result<JSONObject> cb)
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
                if (!(data instanceof JSONObject)) throw new ApiException(200, "", "报价无法确认");
                done(cb, (JSONObject) data);
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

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
                if (!(data instanceof JSONObject)) throw new ApiException(200, "", "云猫下单结果无法确认");
                done(cb, (JSONObject) data);
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    public void shopStatus(String tradeNo, final Result<String> cb)
    {
        final JSONObject body = new JSONObject();
        try { body.put("trade_no", tradeNo); } catch (Exception ignored) {}
        pool.execute(() ->
        {
            try
            {
                JSONObject root = raw(SHOP_BASE + "/shopApi/Pay/query", "POST", null, body);
                int code = root.optInt("code", -1);
                String msg = root.optString("msg", "");
                if (code == 0 && "not pay".equals(msg)) done(cb, "pending");
                else if (code == 1 && "success".equals(msg)) done(cb, "paid");
                else throw new ApiException(200, "", msg.isEmpty() ? "付款状态暂未确认" : msg);
            }
            catch (ApiException e) { fail(cb, e); }
            catch (Exception e) { fail(cb, "网络异常：" + e.getMessage(), 0, ""); }
        });
    }

    // ---------- HTTP ----------

    static class ApiException extends Exception
    {
        final int status;
        final String code;

        ApiException(int status, String code, String message)
        {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    private JSONObject site(String method, String zone, String path, String token, JSONObject body)
        throws Exception
    {
        return raw(base(zone) + path, method, token, body);
    }

    private Object shop(String path, JSONObject body) throws Exception
    {
        JSONObject root = raw(SHOP_BASE + path, "POST", null, body);
        if (root.optInt("code", 0) != 1)
        {
            String msg = root.optString("msg", "");
            if (msg.isEmpty()) msg = root.optString("message", "");
            throw new ApiException(200, "", msg.isEmpty() ? "云猫未返回可确认结果" : msg);
        }
        Object data = root.opt("data");
        if (data == null || data == JSONObject.NULL) throw new ApiException(200, "", "云猫未返回可确认结果");
        return data;
    }

    private JSONObject raw(String url, String method, String token, JSONObject body) throws Exception
    {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("X-Launcher-App", BossSiteClient.APP);
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
        if (token != null && !token.isEmpty())
            conn.setRequestProperty("Authorization", "Bearer " + token);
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
            throw new ApiException(status, code, msg);
        }
        if (text == null || text.trim().isEmpty()) return new JSONObject();
        return new JSONObject(text);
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

    private <T> void done(final Result<T> cb, final T v)
    {
        if (cb == null) return;
        ui.post(() -> cb.ok(v));
    }

    private <T> void fail(final Result<T> cb, final ApiException e)
    {
        fail(cb, e.getMessage(), e.status, e.code);
    }

    private <T> void fail(final Result<T> cb, final String msg, final int status, final String code)
    {
        if (cb == null) return;
        ui.post(() -> cb.fail(msg, status, code));
    }
}
