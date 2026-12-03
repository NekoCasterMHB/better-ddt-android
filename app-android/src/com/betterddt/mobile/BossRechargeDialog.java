package com.betterddt.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 充值模态框（仅支付宝）。
 *
 * 对齐站点 /redeem 的 postpay 流程：
 *  GET /recharge/products 拿 products（id 是字符串）、shop_token、user_contact、postpay_permit
 *  云猫 /shopApi/Shop/getUserChannel 找支付宝通道 → /shopApi/Shop/getGoodsPrice 报价
 *  云猫 /shopApi/Pay/order 直接下单拿 trade_no + payurl（本站 /recharge/checkout 已停用）
 *  POST /recharge/paid 带 permit、unpaid=true 在本地登记这笔未付款订单
 *  打开 catfk 收银台（跳转支付宝官方 excashier，页内可一键打开支付宝 App）
 *  轮询云猫 /shopApi/Pay/query → paid 后 POST /recharge/paid 确认，再轮询 /recharge/intents/{id} 到账
 */
public class BossRechargeDialog
{
    private static final int C_TEXT = 0xFFE6EDF7;
    private static final int C_HINT = 0xFF8FA3BF;
    private static final int C_ERR = 0xFFFF6B6B;
    private static final int C_OK = 0xFF66BB6A;
    private static final int C_ACCENT = 0xFF2A6FD6;
    private static final int C_BTN = 0xFF232B36;
    private static final int C_BORDER = 0xFF2A3441;

    private static final long POLL_MS = 3000;
    private static final long POLL_MAX_MS = 12 * 60 * 1000;

    private final Activity activity;
    private final BossSiteClient client;
    private final Runnable onCredited;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<TextView> chips = new ArrayList<>();

    private LinearLayout productRow;
    private TextView priceLine;
    private TextView payBtn;
    private TextView statusLine;

    private JSONObject catalog;
    private JSONObject selected;
    private String shopToken = "";
    private String userContact = "";
    private String permit = "";
    private int channelId;
    private long totalCents;

    private boolean busy;
    private boolean created;
    private boolean paidNotified;
    private long createdSeq;
    private String tradeNo = "";
    private String payUrl = "";
    private String intentId = "";

    private Dialog dialog;
    private boolean dismissed;
    private boolean polling;
    private int pollGen;
    private long pollStartedAt;

    private BossRechargeDialog(Activity activity, Runnable onCredited)
    {
        this.activity = activity;
        this.onCredited = onCredited;
        this.client = new BossSiteClient(activity);
    }

    public static void show(Activity activity, Runnable onCredited)
    {
        final BossRechargeDialog holder = new BossRechargeDialog(activity, onCredited);
        holder.dialog = NiceDialog.create(activity)
            .title("积分充值")
            .closable(true)
            .content(holder.build())
            .create();
        holder.dialog.setOnDismissListener(d ->
        {
            holder.dismissed = true;
            holder.stopPolling();
        });
        holder.dialog.show();
        holder.load();
    }

    // ---------- 界面 ----------

    private LinearLayout build()
    {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(4), dp(16), dp(8));

        TextView desc = new TextView(activity);
        desc.setText("仅支持支付宝。付款后系统自动核验并到账，只充值到当前登录账号。");
        desc.setTextColor(C_HINT);
        desc.setTextSize(12);
        desc.setLineSpacing(dp(2), 1f);
        box.addView(desc);

        productRow = new LinearLayout(activity);
        productRow.setOrientation(LinearLayout.HORIZONTAL);
        productRow.setPadding(0, dp(10), 0, 0);
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(productRow);
        box.addView(scroll);

        priceLine = new TextView(activity);
        priceLine.setText("应付金额：—");
        priceLine.setTextColor(C_TEXT);
        priceLine.setTextSize(14);
        priceLine.setPadding(0, dp(12), 0, 0);
        box.addView(priceLine);

        payBtn = new TextView(activity);
        payBtn.setText("去支付宝付款");
        payBtn.setTextSize(16);
        payBtn.setTypeface(Typeface.DEFAULT_BOLD);
        payBtn.setGravity(Gravity.CENTER);
        payBtn.setTextColor(Color.WHITE);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(C_ACCENT);
        normal.setCornerRadius(dp(8));
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(0xFF245FB8);
        pressed.setCornerRadius(dp(8));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[0], normal);
        payBtn.setBackground(states);
        payBtn.setClickable(true);
        payBtn.setOnClickListener(v ->
        {
            if (created)
            {
                openPayPage();
                return;
            }
            createOrder();
        });
        LinearLayout.LayoutParams payLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        payLp.topMargin = dp(10);
        box.addView(payBtn, payLp);

        statusLine = new TextView(activity);
        statusLine.setTextColor(C_HINT);
        statusLine.setTextSize(12);
        statusLine.setPadding(0, dp(10), 0, 0);
        box.addView(statusLine);

        TextView check = new TextView(activity);
        check.setText("已付款？点此查询到账状态");
        check.setTextColor(C_ACCENT);
        check.setTextSize(12);
        check.setPadding(0, dp(8), 0, 0);
        check.setOnClickListener(v ->
        {
            if (!intentId.isEmpty() || !tradeNo.isEmpty()) pollOnce();
        });
        box.addView(check);

        setPayEnabled(false);
        return box;
    }

    private void renderProducts()
    {
        productRow.removeAllViews();
        chips.clear();
        if (catalog == null) return;
        JSONArray products = catalog.optJSONArray("products");
        if (products == null || products.length() == 0) return;

        for (int i = 0; i < products.length(); i++)
        {
            JSONObject p = products.optJSONObject(i);
            if (p == null) continue;
            long cents = p.optLong("unit_price_cents", 0);
            long face = p.optLong("face_value", 0);

            TextView chip = new TextView(activity);
            chip.setText("¥" + money(cents) + "\n" + face + " 积分");
            chip.setTextSize(12);
            chip.setGravity(Gravity.CENTER);
            chip.setLineSpacing(dp(1), 1f);
            chip.setPadding(dp(14), dp(8), dp(14), dp(8));
            final JSONObject product = p;
            chip.setOnClickListener(v -> select(product));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            productRow.addView(chip, lp);
            chips.add(chip);
        }
        JSONObject pick = null;
        for (int i = 0; i < products.length(); i++)
        {
            JSONObject p = products.optJSONObject(i);
            if (p != null && p.optLong("unit_price_cents", 0) == 100) pick = p;
        }
        if (pick == null) pick = products.optJSONObject(0);
        if (pick != null) select(pick);
    }

    private void select(JSONObject product)
    {
        selected = product;
        String id = productId(product);
        JSONArray products = catalog == null ? null : catalog.optJSONArray("products");
        for (int i = 0; i < chips.size(); i++)
        {
            boolean on = false;
            if (products != null && i < products.length())
            {
                JSONObject p = products.optJSONObject(i);
                on = p != null && productId(p).equals(id);
            }
            chips.get(i).setBackground(chipBg(on));
            chips.get(i).setTextColor(on ? Color.WHITE : C_TEXT);
        }

        totalCents = product.optLong("unit_price_cents", 0);
        priceLine.setText("应付金额：¥" + money(totalCents));
        setPayEnabled(channelId > 0 && totalCents > 0 && !created);
        if (channelId > 0) quote();
    }

    private String productId(JSONObject p)
    {
        return p == null ? "" : p.optString("id", "");
    }

    private GradientDrawable chipBg(boolean selected)
    {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(8));
        if (selected)
        {
            d.setColor(C_ACCENT);
        }
        else
        {
            d.setColor(C_BTN);
            d.setStroke(dp(1), C_BORDER);
        }
        return d;
    }

    private void setPayEnabled(boolean on)
    {
        payBtn.setEnabled(on);
        payBtn.setAlpha(on ? 1f : 0.5f);
        payBtn.setClickable(true);
    }

    // ---------- 加载 ----------

    private void load()
    {
        setStatus("正在读取充值商品…", C_HINT);
        client.fetchCatalog(client.token(), new BossSiteClient.Result<JSONObject>()
        {
            @Override
            public void ok(JSONObject value)
            {
                catalog = value;
                shopToken = value.optString("shop_token", "");
                userContact = value.optString("user_contact", "");
                permit = value.optString("postpay_permit", "");
                if (!value.optBoolean("enabled", false)
                    || !value.optBoolean("postpay_checkout_enabled", false))
                {
                    setStatus("充值入口暂未开放", C_ERR);
                    return;
                }
                if (permit.isEmpty())
                {
                    setStatus("充值服务暂不可用，请稍后再试", C_ERR);
                    return;
                }
                JSONArray products = value.optJSONArray("products");
                if (products == null || products.length() == 0)
                {
                    setStatus("暂无可购买的充值商品", C_ERR);
                    return;
                }
                loadChannel();
            }

            @Override
            public void fail(String message, int code)
            {
                setStatus("读取充值商品失败：" + message, C_ERR);
            }
        });
    }

    private void loadChannel()
    {
        client.shopChannels(shopToken, new BossSiteClient.Result<JSONArray>()
        {
            @Override
            public void ok(JSONArray value)
            {
                channelId = 0;
                for (int i = 0; i < value.length(); i++)
                {
                    JSONObject c = value.optJSONObject(i);
                    if (c == null) continue;
                    String name = c.optString("name", "") + c.optString("show_name", "");
                    if (name.contains("支付宝") && c.optInt("status", 0) == 1
                        && c.optInt("custom_status", 0) == 1)
                    {
                        channelId = c.optInt("id", 0);
                        break;
                    }
                }
                renderProducts();
                if (channelId <= 0)
                {
                    setStatus("暂无支付宝支付通道，请稍后再试", C_ERR);
                    setPayEnabled(false);
                }
                else
                {
                    setStatus("选择面额后点击下方按钮付款", C_HINT);
                }
            }

            @Override
            public void fail(String message, int code)
            {
                renderProducts();
                setStatus("读取支付通道失败：" + message, C_ERR);
            }
        });
    }

    private void quote()
    {
        if (selected == null || channelId <= 0) return;
        final String goodsKey = selected.optString("goods_key", "");
        final String id = productId(selected);
        if (goodsKey.isEmpty()) return;
        client.shopPrice(shopToken, goodsKey, channelId, new BossSiteClient.Result<JSONObject>()
        {
            @Override
            public void ok(JSONObject value)
            {
                if (selected == null || !productId(selected).equals(id)) return;
                long total = cents(value.opt("total_amount"));
                if (total > 0)
                {
                    totalCents = total;
                    priceLine.setText("应付金额：¥" + money(totalCents));
                    if (!created) setPayEnabled(true);
                }
            }

            @Override
            public void fail(String message, int code)
            {
                setStatus("报价失败：" + message, C_ERR);
            }
        });
    }

    private long cents(Object raw)
    {
        String s = raw == null ? "" : String.valueOf(raw).trim();
        if (!s.matches("\\d+(\\.\\d{1,2})?")) return 0;
        int dot = s.indexOf('.');
        if (dot < 0) return Long.parseLong(s) * 100;
        String yuan = s.substring(0, dot);
        String frac = (s.substring(dot + 1) + "00").substring(0, 2);
        return Long.parseLong(yuan) * 100 + Long.parseLong(frac);
    }

    // ---------- 下单 ----------

    private void createOrder()
    {
        if (busy || selected == null || channelId <= 0 || totalCents <= 0) return;
        final long seq = ++createdSeq;
        busy = true;
        setPayEnabled(false);
        setStatus("正在创建支付订单…", C_HINT);

        final String goodsKey = selected.optString("goods_key", "");
        final String pid = productId(selected);
        final long cents = totalCents;
        final String queryPassword = java.util.UUID.randomUUID().toString().replace("-", "");

        client.createShopOrder(shopToken, goodsKey, userContact, queryPassword, channelId,
            new BossSiteClient.Result<JSONObject>()
            {
                @Override
                public void ok(JSONObject order)
                {
                    if (dismissed || seq != createdSeq) return;
                    tradeNo = order.optString("trade_no", "");
                    payUrl = order.optString("payurl", "");
                    if (tradeNo.isEmpty() || !payUrl.startsWith("https://catfk.com/"))
                    {
                        busy = false;
                        setPayEnabled(true);
                        setStatus("下单结果无法确认，请查看充值记录后再试", C_ERR);
                        return;
                    }
                    created = true;
                    payBtn.setText("重新打开付款页");
                    client.notifyPaid(client.token(), tradeNo, pid, channelId, cents, permit,
                        true, new BossSiteClient.Result<JSONObject>()
                        {
                            @Override
                            public void ok(JSONObject intent)
                            {
                                if (dismissed) return;
                                intentId = intent.optString("id", "");
                            }

                            @Override
                            public void fail(String message, int code) {}
                        });
                    openPayPage();
                    busy = false;
                    setPayEnabled(true);
                    setStatus("已打开支付宝收银台，完成付款后会自动到账", C_OK);
                    startPolling();
                }

                @Override
                public void fail(String message, int code)
                {
                    if (dismissed) return;
                    busy = false;
                    setPayEnabled(true);
                    setStatus("下单失败：" + message, C_ERR);
                }
            });
    }

    /** 打开 catfk 收银台（跳转到支付宝官方 excashier 页面，页内可一键打开支付宝 App） */
    private void openPayPage()
    {
        if (payUrl.isEmpty()) return;
        try
        {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(payUrl));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        }
        catch (Exception e)
        {
            setStatus("无法打开浏览器，请手动打开：" + payUrl, C_ERR);
        }
    }

    // ---------- 状态轮询 ----------

    private void startPolling()
    {
        if (dismissed) return;
        polling = true;
        pollGen++;
        pollStartedAt = System.currentTimeMillis();
        pollOnce();
    }

    private void stopPolling()
    {
        polling = false;
        pollGen++;
        ui.removeCallbacksAndMessages(null);
    }

    private void pollOnce()
    {
        if (dismissed) return;
        final int my = ++pollGen;
        if (!paidNotified && !tradeNo.isEmpty())
        {
            client.shopStatus(tradeNo, new BossSiteClient.Result<String>()
            {
                @Override
                public void ok(String state)
                {
                    if (my != pollGen || dismissed) return;
                    if (!"paid".equals(state))
                    {
                        setStatus("等待付款…（付款后自动到账，可点下方查询）", C_HINT);
                        schedulePoll();
                        return;
                    }
                    confirmPaid(my);
                }

                @Override
                public void fail(String message, int code)
                {
                    if (my != pollGen || dismissed) return;
                    schedulePoll();
                }
            });
            return;
        }
        if (paidNotified && !intentId.isEmpty())
        {
            client.getIntent(client.token(), intentId, new BossSiteClient.Result<JSONObject>()
            {
                @Override
                public void ok(JSONObject value)
                {
                    if (my != pollGen || dismissed) return;
                    String state = value.optString("state", "");
                    long granted = value.optLong("granted_points", 0);
                    long expected = value.optLong("expected_points", 0);
                    if ("succeeded".equals(state))
                    {
                        stopPolling();
                        payBtn.setText("已到账");
                        setPayEnabled(false);
                        setStatus("充值成功，已到账 " + (granted > 0 ? granted : expected) + " 积分", C_OK);
                        if (onCredited != null) onCredited.run();
                        return;
                    }
                    if ("closed".equals(state))
                    {
                        stopPolling();
                        setStatus("支付订单已关闭，请重新下单", C_ERR);
                        setPayEnabled(true);
                        return;
                    }
                    if ("review".equals(state) || "partial".equals(state))
                    {
                        setStatus("付款已确认，正在人工核实，请勿重复付款", C_HINT);
                    }
                    else if ("processing".equals(state))
                    {
                        setStatus("已付款，正在充值…", C_HINT);
                    }
                    else
                    {
                        setStatus("已付款，系统核验中（" + stateLabel(state) + "）", C_HINT);
                    }
                    schedulePoll();
                }

                @Override
                public void fail(String message, int code)
                {
                    if (my != pollGen || dismissed) return;
                    schedulePoll();
                }
            });
            return;
        }
        // 本地登记还没回来：稍后再查
        schedulePoll();
    }

    private void confirmPaid(final int my)
    {
        client.notifyPaid(client.token(), tradeNo, productId(selected), channelId,
            totalCents, permit, false, new BossSiteClient.Result<JSONObject>()
            {
                @Override
                public void ok(JSONObject intent)
                {
                    if (my != pollGen || dismissed) return;
                    intentId = intent.optString("id", "");
                    paidNotified = true;
                    setStatus("已付款，正在充值…", C_HINT);
                    if (intentId.isEmpty()) schedulePoll();
                    else pollOnce();
                }

                @Override
                public void fail(String message, int code)
                {
                    if (my != pollGen || dismissed) return;
                    setStatus("付款已确认，正在重试到账确认…", C_HINT);
                    schedulePoll();
                }
            });
    }

    private void schedulePoll()
    {
        if (!polling || dismissed) return;
        if (System.currentTimeMillis() - pollStartedAt > POLL_MAX_MS)
        {
            polling = false;
            setStatus("等待超时，可点「已付款？查询到账状态」或到充值记录查看", C_HINT);
            return;
        }
        ui.postDelayed(this::pollOnce, POLL_MS);
    }

    private String stateLabel(String state)
    {
        switch (state)
        {
            case "ready": return "正在受理购买";
            case "sending": return "正在创建订单";
            case "create_unknown": return "创建结果待确认";
            case "quote_changed": return "报价已变化";
            case "await_pay": return "等待付款";
            case "closed": return "已关闭";
            case "processing": return "充值中";
            case "succeeded": return "已到账";
            case "partial": return "部分到账";
            case "review": return "待核实";
            case "await_account": return "账号待核实";
            default: return state.isEmpty() ? "状态暂未确认" : state;
        }
    }

    // ---------- 小工具 ----------

    private void setStatus(String text, int color)
    {
        statusLine.setText(text);
        statusLine.setTextColor(color);
    }

    private String money(long cents)
    {
        return String.format(Locale.ROOT, "%.2f", cents / 100.0);
    }

    private int dp(int v)
    {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
