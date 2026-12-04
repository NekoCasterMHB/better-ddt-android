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
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 积分充值模态框（仅支付宝）。
 *
 * 与 Open API 的 BossSiteClient 分开：这里使用当前区服官网的 /api/v1 会话
 * （QQ 邮箱验证码登录，token 按区服本地保存），再走云猫 postpay 链路调起支付宝。
 *
 * 首次使用该区服会先在框内登录官网账号；之后直接展示面额。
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
    private static final long LOGIN_POLL_MS = 1200;

    private final Activity activity;
    private final String zone;
    private final String presetQq;
    private final BossRechargeClient client;
    private final Runnable onCredited;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<TextView> chips = new ArrayList<>();

    private LinearLayout loginBox;
    private EditText qqInput;
    private EditText codeInput;
    private Button sendBtn;
    private TextView loginBtn;
    private TextView loginStatus;

    private LinearLayout productBox;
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
    private long pollStartedAt;
    private int countGen;

    private BossRechargeDialog(Activity activity, String qq, Runnable onCredited)
    {
        this.activity = activity;
        this.zone = new BossSiteClient(activity).zone();
        this.presetQq = qq == null ? "" : qq;
        this.onCredited = onCredited;
        this.client = new BossRechargeClient(activity);
    }

    public static void show(Activity activity, String qq, Runnable onCredited)
    {
        final BossRechargeDialog holder = new BossRechargeDialog(activity, qq, onCredited);
        holder.dialog = NiceDialog.create(activity)
            .title("积分充值 · " + BossSiteClient.zoneLabel(holder.zone))
            .closable(true)
            .maxHeight(0.92f)
            .content(holder.build())
            .create();
        holder.dialog.setOnDismissListener(d ->
        {
            holder.dismissed = true;
            holder.stopPolling();
        });
        holder.dialog.show();
        if (holder.client.hasToken(holder.zone))
        {
            holder.showProducts();
            holder.loadCatalog();
        }
        else
        {
            holder.showLogin();
        }
    }

    // ---------- 界面 ----------

    private LinearLayout build()
    {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(8));

        TextView desc = new TextView(activity);
        desc.setText("仅支持支付宝。付款后系统自动核验并到账，只充值到当前区服账号。");
        desc.setTextColor(C_HINT);
        desc.setTextSize(12);
        desc.setLineSpacing(dp(2), 1f);
        root.addView(desc);

        // 官网登录（首次使用该区服）
        loginBox = new LinearLayout(activity);
        loginBox.setOrientation(LinearLayout.VERTICAL);
        loginBox.setVisibility(View.GONE);
        TextView loginTitle = new TextView(activity);
        loginTitle.setText("首次充值需登录官网账号（验证码发到 QQ 邮箱）");
        loginTitle.setTextColor(C_TEXT);
        loginTitle.setTextSize(13);
        loginTitle.setPadding(0, dp(10), 0, dp(4));
        loginBox.addView(loginTitle);

        LinearLayout qqRow = new LinearLayout(activity);
        qqRow.setOrientation(LinearLayout.HORIZONTAL);
        qqRow.setGravity(Gravity.CENTER_VERTICAL);
        qqInput = new EditText(activity);
        qqInput.setHint("QQ 号");
        qqInput.setTextSize(14);
        qqInput.setSingleLine(true);
        qqInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        qqInput.setText(presetQq);
        qqRow.addView(qqInput, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sendBtn = new Button(activity);
        sendBtn.setText("获取验证码");
        sendBtn.setTextSize(12);
        sendBtn.setAllCaps(false);
        sendBtn.setMinHeight(0);
        sendBtn.setMinimumHeight(0);
        sendBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        sendBtn.setOnClickListener(v -> sendCode());
        qqRow.addView(sendBtn);
        loginBox.addView(qqRow);

        codeInput = new EditText(activity);
        codeInput.setHint("6 位验证码");
        codeInput.setTextSize(14);
        codeInput.setSingleLine(true);
        codeInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        codeInput.setFilters(new android.text.InputFilter[]{
            new android.text.InputFilter.LengthFilter(6)});
        loginBox.addView(codeInput);

        loginBtn = bigAction("登录官网账号", true);
        loginBtn.setOnClickListener(v -> login());
        LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lb.topMargin = dp(6);
        loginBox.addView(loginBtn, lb);

        loginStatus = new TextView(activity);
        loginStatus.setTextColor(C_HINT);
        loginStatus.setTextSize(12);
        loginStatus.setPadding(0, dp(6), 0, 0);
        loginBox.addView(loginStatus);
        root.addView(loginBox);

        // 商品
        productBox = new LinearLayout(activity);
        productBox.setOrientation(LinearLayout.VERTICAL);
        productBox.setVisibility(View.GONE);

        productRow = new LinearLayout(activity);
        productRow.setOrientation(LinearLayout.HORIZONTAL);
        productRow.setPadding(0, dp(10), 0, 0);
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(productRow);
        productBox.addView(scroll);

        priceLine = new TextView(activity);
        priceLine.setText("应付金额：—");
        priceLine.setTextColor(C_TEXT);
        priceLine.setTextSize(14);
        priceLine.setPadding(0, dp(12), 0, 0);
        productBox.addView(priceLine);

        payBtn = bigAction("去支付宝付款", true);
        payBtn.setOnClickListener(v ->
        {
            if (created) openPayPage();
            else createOrder();
        });
        LinearLayout.LayoutParams payLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        payLp.topMargin = dp(10);
        productBox.addView(payBtn, payLp);

        statusLine = new TextView(activity);
        statusLine.setTextColor(C_HINT);
        statusLine.setTextSize(12);
        statusLine.setPadding(0, dp(10), 0, 0);
        productBox.addView(statusLine);

        TextView check = new TextView(activity);
        check.setText("已付款？点此查询到账状态");
        check.setTextColor(C_ACCENT);
        check.setTextSize(12);
        check.setPadding(0, dp(8), 0, 0);
        check.setOnClickListener(v ->
        {
            if (!intentId.isEmpty() || !tradeNo.isEmpty()) pollOnce();
        });
        productBox.addView(check);

        root.addView(productBox);
        setPayEnabled(false);
        return root;
    }

    private TextView bigAction(String text, boolean primary)
    {
        TextView b = new TextView(activity);
        b.setText(text);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setClickable(true);
        b.setFocusable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(8));
        if (primary)
        {
            bg.setColor(C_ACCENT);
            b.setTextColor(Color.WHITE);
        }
        else
        {
            bg.setColor(C_BTN);
            bg.setStroke(dp(1), C_BORDER);
            b.setTextColor(C_TEXT);
        }
        b.setBackground(bg);
        return b;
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

    private void showLogin()
    {
        loginBox.setVisibility(View.VISIBLE);
        productBox.setVisibility(View.GONE);
    }

    private void showProducts()
    {
        loginBox.setVisibility(View.GONE);
        productBox.setVisibility(View.VISIBLE);
    }

    // ---------- 官网登录 ----------

    private void sendCode()
    {
        final String qq = qqInput.getText().toString().trim();
        if (!qq.matches("^[1-9][0-9]{4,11}$"))
        {
            loginStatus.setText("请输入 5~12 位 QQ 号");
            loginStatus.setTextColor(C_ERR);
            return;
        }
        sendBtn.setEnabled(false);
        loginStatus.setText("正在发送验证码…");
        loginStatus.setTextColor(C_HINT);
        client.sendCode(zone, qq, new BossRechargeClient.Result<String>()
        {
            @Override
            public void ok(String value)
            {
                loginStatus.setText("验证码已发送到 " + qq + "@qq.com 邮箱");
                loginStatus.setTextColor(C_OK);
                countdown(60);
            }

            @Override
            public void fail(String message, int status, String code)
            {
                sendBtn.setEnabled(true);
                loginStatus.setText("发送失败：" + message);
                loginStatus.setTextColor(C_ERR);
            }
        });
    }

    private void countdown(final int seconds)
    {
        final int mine = ++countGen;
        countdownTick(seconds, mine);
    }

    private void countdownTick(final int seconds, final int mine)
    {
        if (mine != countGen) return;
        if (seconds <= 0)
        {
            sendBtn.setText("获取验证码");
            sendBtn.setEnabled(true);
            return;
        }
        sendBtn.setText("重新发送（" + seconds + "s）");
        ui.postDelayed(() -> countdownTick(seconds - 1, mine), 1000);
    }

    private void login()
    {
        final String qq = qqInput.getText().toString().trim();
        final String code = codeInput.getText().toString().trim();
        if (!qq.matches("^[1-9][0-9]{4,11}$"))
        {
            loginStatus.setText("请输入 5~12 位 QQ 号");
            loginStatus.setTextColor(C_ERR);
            return;
        }
        if (code.length() != 6)
        {
            loginStatus.setText("请输入 6 位验证码");
            loginStatus.setTextColor(C_ERR);
            return;
        }
        loginBtn.setEnabled(false);
        loginBtn.setAlpha(0.6f);
        loginStatus.setText("正在登录…");
        loginStatus.setTextColor(C_HINT);
        client.login(zone, qq, code, new BossRechargeClient.Result<String>()
        {
            @Override
            public void ok(String token)
            {
                loginBtn.setEnabled(true);
                loginBtn.setAlpha(1f);
                client.saveSession(zone, token, qq);
                codeInput.setText("");
                hideKeyboard();
                showProducts();
                loadCatalog();
            }

            @Override
            public void fail(String message, int status, String code)
            {
                loginBtn.setEnabled(true);
                loginBtn.setAlpha(1f);
                loginStatus.setText("登录失败：" + message);
                loginStatus.setTextColor(C_ERR);
            }
        });
    }

    // ---------- 商品 ----------

    private void loadCatalog()
    {
        setStatus("正在读取充值商品…", C_HINT);
        client.fetchCatalog(zone, client.token(zone), new BossRechargeClient.Result<JSONObject>()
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
            public void fail(String message, int status, String code)
            {
                setStatus("读取充值商品失败：" + message, C_ERR);
            }
        });
    }

    private void loadChannel()
    {
        client.shopChannels(shopToken, new BossRechargeClient.Result<JSONArray>()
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
            public void fail(String message, int status, String code)
            {
                renderProducts();
                setStatus("读取支付通道失败：" + message, C_ERR);
            }
        });
    }

    private void renderProducts()
    {
        productRow.removeAllViews();
        chips.clear();
        if (catalog == null) return;
        JSONArray products = catalog.optJSONArray("products");
        if (products == null) return;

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

    private void setPayEnabled(boolean on)
    {
        payBtn.setEnabled(on);
        payBtn.setAlpha(on ? 1f : 0.5f);
        payBtn.setClickable(true);
    }

    private void quote()
    {
        if (selected == null || channelId <= 0) return;
        final String goodsKey = selected.optString("goods_key", "");
        final String id = productId(selected);
        if (goodsKey.isEmpty()) return;
        client.shopPrice(shopToken, goodsKey, channelId, new BossRechargeClient.Result<JSONObject>()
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
            public void fail(String message, int status, String code)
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
            new BossRechargeClient.Result<JSONObject>()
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
                    client.notifyPaid(zone, client.token(zone), tradeNo, pid, channelId, cents,
                        permit, true, new BossRechargeClient.Result<JSONObject>()
                        {
                            @Override
                            public void ok(JSONObject intent)
                            {
                                if (dismissed) return;
                                intentId = intent.optString("id", "");
                            }

                            @Override
                            public void fail(String message, int status, String code) {}
                        });
                    openPayPage();
                    busy = false;
                    setPayEnabled(true);
                    setStatus("已打开支付宝收银台，完成付款后会自动到账", C_OK);
                    startPolling();
                }

                @Override
                public void fail(String message, int status, String code)
                {
                    if (dismissed) return;
                    busy = false;
                    setPayEnabled(true);
                    setStatus("下单失败：" + message, C_ERR);
                }
            });
    }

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

    // ---------- 轮询 ----------

    private void startPolling()
    {
        if (dismissed) return;
        polling = true;
        pollStartedAt = System.currentTimeMillis();
        pollOnce();
    }

    private void stopPolling()
    {
        polling = false;
        ui.removeCallbacksAndMessages(null);
    }

    private void pollOnce()
    {
        if (dismissed) return;
        if (!paidNotified && !tradeNo.isEmpty())
        {
            client.shopStatus(tradeNo, new BossRechargeClient.Result<String>()
            {
                @Override
                public void ok(String state)
                {
                    if (dismissed) return;
                    if (!"paid".equals(state))
                    {
                        setStatus("等待付款…（付款后自动到账，可点下方查询）", C_HINT);
                        schedule();
                        return;
                    }
                    confirmPaid();
                }

                @Override
                public void fail(String message, int status, String code)
                {
                    if (dismissed) return;
                    schedule();
                }
            });
            return;
        }
        if (paidNotified && !intentId.isEmpty())
        {
            client.getIntent(zone, client.token(zone), intentId,
                new BossRechargeClient.Result<JSONObject>()
                {
                    @Override
                    public void ok(JSONObject value)
                    {
                        if (dismissed) return;
                        String state = value.optString("state", "");
                        long granted = value.optLong("granted_points", 0);
                        long expected = value.optLong("expected_points", 0);
                        if ("succeeded".equals(state))
                        {
                            stopPolling();
                            payBtn.setText("已到账");
                            setPayEnabled(false);
                            setStatus("充值成功，已到账 "
                                + (granted > 0 ? granted : expected) + " 积分", C_OK);
                            Toast.makeText(activity, "充值成功，积分已到账", Toast.LENGTH_SHORT).show();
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
                            setStatus("已付款，系统核验中…", C_HINT);
                        }
                        schedule();
                    }

                    @Override
                    public void fail(String message, int status, String code)
                    {
                        if (dismissed) return;
                        schedule();
                    }
                });
            return;
        }
        schedule();
    }

    private void confirmPaid()
    {
        JSONObject product = selected;
        client.notifyPaid(zone, client.token(zone), tradeNo, productId(product), channelId,
            totalCents, permit, false, new BossRechargeClient.Result<JSONObject>()
            {
                @Override
                public void ok(JSONObject intent)
                {
                    if (dismissed) return;
                    intentId = intent.optString("id", "");
                    paidNotified = true;
                    setStatus("已付款，正在充值…", C_HINT);
                    pollOnce();
                }

                @Override
                public void fail(String message, int status, String code)
                {
                    if (dismissed) return;
                    setStatus("付款已确认，正在重试到账确认…", C_HINT);
                    schedule();
                }
            });
    }

    private void schedule()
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

    // ---------- 工具 ----------

    private void setStatus(String text, int color)
    {
        statusLine.setText(text);
        statusLine.setTextColor(color);
    }

    private String money(long cents)
    {
        return String.format(Locale.ROOT, "%.2f", cents / 100.0);
    }

    private void hideKeyboard()
    {
        try
        {
            android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) activity
                    .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(qqInput.getWindowToken(), 0);
        }
        catch (Exception ignored) {}
    }

    private int dp(int v)
    {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
