package com.betterddt.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Boss 战下单（Open API v1）。
 *
 * 频道 1~3、房间号、可选密码；提交后遮罩显示服务端 stage_text；
 * 每 1.6s 轮询，is_terminal 停止；取消按钮严格跟 can_cancel。
 * 频道/房间号/有无密码/密码在本进程内记忆（关闭弹窗后仍保留）。
 */
public class BossOrderDialog
{
    private static final int C_TEXT = 0xFFE6EDF7;
    private static final int C_HINT = 0xFF8FA3BF;
    private static final int C_ERR = 0xFFFF6B6B;
    private static final int C_OK = 0xFF66BB6A;
    private static final int C_WARN = 0xFFE6A23C;
    private static final int C_ACCENT = 0xFF2A6FD6;
    private static final int C_CARD_BG = 0xFF1A2029;
    private static final int C_BORDER = 0xFF2A3441;

    private static final long POLL_MS = 1600;

    private static int sChannel = 1;
    private static String sRoom = "";
    private static String sPassword = "";
    private static boolean sHasPassword;

    private final Activity activity;
    private final BossSiteClient client;
    private BossSiteClient.Me me;
    private final Runnable onChanged;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private NiceDialog builder;
    private Dialog dialog;
    private FrameLayout orderWrap;
    private View overlay;
    private TextView maskText;
    private TextView costValue;
    private Spinner channelSpinner;
    private EditText roomInput;
    private CheckBox passwordCheck;
    private EditText passwordInput;
    private TextView submitBtn;
    private TextView status;
    private TextView modeInfo;
    private boolean consignmentMode;
    private long consignmentPrice;

    private boolean busy;
    private BossSiteClient.Order activeOrder;
    private String requestId = "";
    private String requestFingerprint = "";
    private boolean polling;

    private BossOrderDialog(Activity activity, BossSiteClient.Me me, Runnable onChanged)
    {
        this.activity = activity;
        this.me = me;
        this.onChanged = onChanged;
        this.client = new BossSiteClient(activity);
        applyModeFromMe();
    }

    /** 平台不可下单、第三方可下单且价格有效时走代售。 */
    private static boolean isConsignment(BossSiteClient.Me m)
    {
        return m != null && !m.availability.canOrder
            && m.consignment.canOrder && m.consignment.lowestPrice > 0;
    }

    private void applyModeFromMe()
    {
        consignmentMode = isConsignment(me);
        consignmentPrice = consignmentMode
            ? me.consignment.lowestPrice : (me == null ? 0 : me.pricing.basePrice);
    }

    public static void show(Activity activity, BossSiteClient.Me me, Runnable onChanged)
    {
        final BossOrderDialog holder = new BossOrderDialog(activity, me, onChanged);
        holder.builder = NiceDialog.create(activity)
            .title("Boss 战下单")
            .closable(true)
            .maxHeight(0.9f)
            .content(holder.buildContent())
            .footer(holder.buildFooter());
        holder.dialog = holder.builder.create();
        holder.dialog.setOnDismissListener(d -> holder.stopPolling());
        holder.dialog.show();
        holder.updateTitle();
        holder.renderMode();
        holder.renderPrice();
    }

    // ---------- 界面 ----------

    private FrameLayout buildContent()
    {
        orderWrap = new FrameLayout(activity);
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(4), dp(2), dp(4), dp(2));

        modeInfo = new TextView(activity);
        modeInfo.setTextSize(12);
        modeInfo.setLineSpacing(dp(2), 1f);
        form.addView(modeInfo);

        LinearLayout costRow = new LinearLayout(activity);
        costRow.setOrientation(LinearLayout.HORIZONTAL);
        costRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView costLabel = new TextView(activity);
        costLabel.setText("预计消耗");
        costLabel.setTextColor(C_HINT);
        costLabel.setTextSize(13);
        costRow.addView(costLabel, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        costValue = new TextView(activity);
        costValue.setTextColor(C_TEXT);
        costValue.setTypeface(Typeface.DEFAULT_BOLD);
        costValue.setTextSize(16);
        costValue.setText("—");
        costRow.addView(costValue);
        form.addView(costRow);

        LinearLayout channelRow = new LinearLayout(activity);
        channelRow.setOrientation(LinearLayout.HORIZONTAL);
        channelRow.setGravity(Gravity.CENTER_VERTICAL);
        channelRow.addView(label("频道"));
        channelSpinner = new Spinner(activity);
        String[] channels = {"1 频道", "2 频道", "3 频道"};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity,
            android.R.layout.simple_spinner_item, channels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        channelSpinner.setAdapter(adapter);
        channelSpinner.setSelection(Math.max(0, Math.min(2, sChannel - 1)));
        channelSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener()
        {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id)
            {
                sChannel = position + 1;
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        channelRow.addView(channelSpinner, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams channelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        channelLp.topMargin = dp(8);
        form.addView(channelRow, channelLp);

        LinearLayout roomRow = new LinearLayout(activity);
        roomRow.setOrientation(LinearLayout.HORIZONTAL);
        roomRow.setGravity(Gravity.CENTER_VERTICAL);
        roomRow.addView(label("房间号"));
        roomInput = new EditText(activity);
        roomInput.setHint("请输入房间号");
        roomInput.setTextSize(14);
        roomInput.setSingleLine(true);
        roomInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        roomInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        roomInput.setText(sRoom);
        roomInput.addTextChangedListener(new android.text.TextWatcher()
        {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable e)
            {
                sRoom = e.toString().trim();
            }
        });
        roomRow.addView(roomInput, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams roomLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        roomLp.topMargin = dp(4);
        form.addView(roomRow, roomLp);

        passwordCheck = new CheckBox(activity);
        passwordCheck.setText("房间有密码");
        passwordCheck.setTextColor(C_TEXT);
        passwordCheck.setTextSize(13);
        passwordCheck.setChecked(sHasPassword);
        passwordCheck.setOnCheckedChangeListener((b, on) ->
        {
            sHasPassword = on;
            passwordInput.setVisibility(on ? View.VISIBLE : View.GONE);
        });
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        checkLp.topMargin = dp(2);
        form.addView(passwordCheck, checkLp);

        passwordInput = new EditText(activity);
        passwordInput.setHint("请输入房间密码");
        passwordInput.setTextSize(14);
        passwordInput.setSingleLine(true);
        passwordInput.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        passwordInput.setText(sPassword);
        passwordInput.setVisibility(sHasPassword ? View.VISIBLE : View.GONE);
        passwordInput.addTextChangedListener(new android.text.TextWatcher()
        {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable e)
            {
                sPassword = e.toString().trim();
            }
        });
        form.addView(passwordInput);

        orderWrap.addView(form, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout mask = new FrameLayout(activity);
        mask.setBackgroundColor(0xCC000000);
        maskText = new TextView(activity);
        maskText.setText("订单执行中…");
        maskText.setTextColor(Color.WHITE);
        maskText.setTextSize(15);
        maskText.setTypeface(Typeface.DEFAULT_BOLD);
        maskText.setGravity(Gravity.CENTER);
        maskText.setPadding(dp(16), 0, dp(16), 0);
        mask.addView(maskText, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER));
        mask.setClickable(true);
        mask.setVisibility(View.GONE);
        orderWrap.addView(mask, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = mask;
        return orderWrap;
    }

    private LinearLayout buildFooter()
    {
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(0, dp(6), 0, 0);
        status = new TextView(activity);
        status.setTextColor(C_HINT);
        status.setTextSize(12);
        status.setVisibility(View.GONE);
        footer.addView(status);

        submitBtn = new TextView(activity);
        submitBtn.setText("确认下单");
        submitBtn.setTextSize(16);
        submitBtn.setTypeface(Typeface.DEFAULT_BOLD);
        submitBtn.setGravity(Gravity.CENTER);
        submitBtn.setTextColor(Color.WHITE);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(C_ACCENT);
        normal.setCornerRadius(dp(8));
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(0xFF245FB8);
        pressed.setCornerRadius(dp(8));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[0], normal);
        submitBtn.setBackground(states);
        submitBtn.setClickable(true);
        submitBtn.setOnClickListener(v ->
        {
            if (activeOrder != null) cancelActive();
            else confirm();
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        btnLp.topMargin = dp(4);
        footer.addView(submitBtn, btnLp);
        return footer;
    }

    private TextView label(String text)
    {
        TextView t = new TextView(activity);
        t.setText(text);
        t.setTextColor(C_HINT);
        t.setTextSize(13);
        t.setPadding(0, 0, dp(10), 0);
        t.setMinWidth(dp(60));
        return t;
    }

    // ---------- 标题 / 价格 ----------

    private void updateTitle()
    {
        if (builder == null) return;
        String zone = BossSiteClient.zoneLabel(me == null ? client.zone() : me.zone);
        long bal = me == null ? 0
            : (consignmentMode ? me.points.paidAvailable : me.points.available);
        String state;
        if (consignmentMode)
        {
            state = "平台售罄";
        }
        else if (me != null && me.availability.canOrder)
        {
            state = "无需排队";
        }
        else
        {
            state = me == null || me.availability.statusText.isEmpty()
                ? "暂不可下单" : me.availability.statusText;
        }
        builder.titleText("Boss 战下单（" + zone + " · "
            + (consignmentMode ? "付费积分 " : "积分 ") + bal
            + (state.isEmpty() ? "" : " · " + state) + "）");
    }

    /** 平台单 / 代售单的价格说明。 */
    private void renderMode()
    {
        if (modeInfo == null) return;
        if (consignmentMode)
        {
            modeInfo.setText("代售履约：当前每单 " + consignmentPrice + " 积分\n"
                + "仅限充值/寄售付费积分，当前付费积分 "
                + (me == null ? 0 : me.points.paidAvailable));
            modeInfo.setTextColor(C_WARN);
            modeInfo.setTypeface(Typeface.DEFAULT_BOLD);
        }
        else
        {
            long base = me == null ? 0 : me.pricing.basePrice;
            long est = me == null ? base : me.pricing.estimatedPrice;
            modeInfo.setText("平台第一方：预估实扣 " + est + " 分（按 " + base + " 分预占）");
            modeInfo.setTextColor(C_HINT);
            modeInfo.setTypeface(Typeface.DEFAULT);
        }
        if (activeOrder == null)
        {
            submitBtn.setText(consignmentMode ? "确认付费积分下单" : "确认下单");
        }
    }

    /** 询价/切回平台后刷新整个弹窗。 */
    private void applyMe(BossSiteClient.Me m)
    {
        me = m;
        applyModeFromMe();
        updateTitle();
        renderMode();
        renderPrice();
    }

    private void renderPrice()
    {
        long price = consignmentMode ? consignmentPrice
            : (me == null ? 0 : me.pricing.basePrice);
        long est = me == null ? 0 : me.pricing.estimatedPrice;
        if (price <= 0)
        {
            costValue.setText("—");
            return;
        }
        String num = String.valueOf(price);
        String tail = consignmentMode ? " 积分/单" : " 积分";
        if (!consignmentMode && est > 0 && est != price) tail += "（预估实扣 " + est + "）";
        SpannableStringBuilder sb = new SpannableStringBuilder(num + tail);
        sb.setSpan(new ForegroundColorSpan(C_ACCENT), 0, num.length(),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, num.length(),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        costValue.setText(sb);
    }

    // ---------- 下单 ----------

    private void confirm()
    {
        if (busy || activeOrder != null) return;
        final int channel = channelSpinner.getSelectedItemPosition() + 1;
        final int room;
        try
        {
            room = Integer.parseInt(roomInput.getText().toString().trim());
        }
        catch (Exception e)
        {
            setStatus("请输入正确的房间号", C_ERR);
            return;
        }
        if (room <= 0)
        {
            setStatus("请输入正确的房间号", C_ERR);
            return;
        }
        if (consignmentMode)
        {
            if (consignmentPrice <= 0)
            {
                setStatus("代售价格无效，请关闭后重新打开", C_ERR);
                return;
            }
            if (me != null && me.points.paidAvailable < consignmentPrice)
            {
                setStatus("付费积分不足：代售需要 " + consignmentPrice
                    + "，当前付费 " + me.points.paidAvailable, C_ERR);
                offerTopUp("付费积分不足",
                    "代售单只能使用充值/寄售付费积分。\n当前付费积分 "
                        + me.points.paidAvailable + "，当前每单 " + consignmentPrice
                        + " 积分。\n可以去官网充值，或从其他区 0 手续费转入。");
                return;
            }
        }
        else if (me != null && me.points.available < me.pricing.basePrice)
        {
            setStatus("可用积分不足，请先充值或从其他区转入", C_ERR);
            offerTopUp("可用积分不足",
                "平台下单需要 " + me.pricing.basePrice + " 分（当前可用 "
                    + me.points.available + "）。\n可以去官网充值，或从其他区 0 手续费转入。");
            return;
        }
        final String password = passwordCheck.isChecked()
            ? passwordInput.getText().toString().trim() : "";

        String priceLine = consignmentMode
            ? "代售单价 " + consignmentPrice + " 积分/单，仅扣除付费积分。"
            : "基础价 " + (me == null ? "-" : me.pricing.basePrice)
                + " 积分（预估实扣 " + (me == null ? "-" : me.pricing.estimatedPrice) + "）。";
        NiceDialog.create(activity)
            .title(consignmentMode ? "确认付费积分下单" : "确认下单")
            .message("将下单到 " + BossSiteClient.zoneLabel(client.zone())
                + " · " + channel + " 频 " + room + " 房"
                + (password.isEmpty() ? "" : "（含密码）") + "。\n"
                + priceLine + "\n取消或失败会全额释放预占。确认继续？")
            .positive(consignmentMode ? "确认付费积分下单" : "确认下单",
                () -> submit(channel, room, password))
            .negative("取消", null)
            .create()
            .show();
    }

    private void submit(final int channel, final int room, final String password)
    {
        // 幂等键：同一区服+频道+房间+密码+履约模式+价格才复用 request_id
        String fpr = client.zone() + "|" + channel + "|" + room + "|" + password
            + "|" + (consignmentMode ? "c" + consignmentPrice : "p");
        if (!fpr.equals(requestFingerprint))
        {
            requestFingerprint = fpr;
            requestId = java.util.UUID.randomUUID().toString();
        }
        sChannel = channel;
        sRoom = String.valueOf(room);
        sPassword = password;
        sHasPassword = !password.isEmpty();

        busy = true;
        submitBtn.setAlpha(0.6f);
        setStatus(consignmentMode ? "正在提交代售单…" : "正在提交订单…", C_HINT);
        client.createOrder(client.token(), channel, room, password, requestId,
            consignmentMode ? "consignment" : null, consignmentPrice,
            new BossSiteClient.Result<BossSiteClient.Order>()
            {
                @Override
                public void ok(BossSiteClient.Order value)
                {
                    busy = false;
                    submitBtn.setAlpha(1f);
                    // 下单成功后换新幂等键，避免同房间下一单复用旧 request_id
                    requestFingerprint = "";
                    requestId = "";
                    activeOrder = value;
                    applyActive(value);
                    Toast.makeText(activity,
                        consignmentMode ? "代售订单已受理，等待 Boss 号进房" : "已下单，Boss 号正在前往房间",
                        Toast.LENGTH_SHORT).show();
                    if (onChanged != null) onChanged.run();
                    startPolling();
                }

                @Override
                public void fail(String message, int status, String code)
                {
                    busy = false;
                    submitBtn.setAlpha(1f);
                    setStatus("下单失败：" + friendly(code, message), C_ERR);
                }

                @Override
                public void failDetail(BossSiteClient.ApiException e)
                {
                    busy = false;
                    submitBtn.setAlpha(1f);
                    handleSubmitError(e, channel, room, password);
                }
            });
    }

    /** 下单失败分类处理：价变二次确认 / 模式互斥 / 积分不足 / 顶号 / 超时幂等。 */
    private void handleSubmitError(final BossSiteClient.ApiException e,
                                   final int channel, final int room, final String password)
    {
        if (e.status == 401)
        {
            client.clearSession();
            setStatus("SESSION_REPLACED".equals(e.code)
                ? "账号已在其他设备登录登录器，当前已下线" : "登录已失效，请重新登录", C_ERR);
            if (dialog != null) dialog.dismiss();
            return;
        }
        if (e.status == 0)
        {
            // 没有收到 HTTP 响应：保留 request_id，原样重试不会重复扣费/下单
            setStatus("下单请求超时，可原样重试", C_ERR);
            return;
        }

        switch (e.code)
        {
            case "CONSIGNMENT_PRICE_CHANGED":
            {
                final long cur = e.currentPrice;
                requestFingerprint = "";
                requestId = "";
                if (onChanged != null) onChanged.run();
                if (cur <= 0)
                {
                    setStatus("代售价格已变动，请刷新后重试", C_ERR);
                    return;
                }
                NiceDialog.create(activity)
                    .title("代售价格已变动")
                    .message("代售最低价已变为 " + cur + " 积分，是否按新价继续下单？")
                    .positive("按新价下单", () ->
                    {
                        consignmentPrice = cur;
                        renderPrice();
                        renderMode();
                        submit(channel, room, password);
                    })
                    .negative("放弃", () -> setStatus("已放弃按新价下单", C_HINT))
                    .create()
                    .show();
                return;
            }
            case "CONSIGNMENT_FIRST_PARTY_AVAILABLE":
                requestFingerprint = "";
                requestId = "";
                setStatus("平台已恢复接单，已切回平台下单模式", C_OK);
                client.fetchMe(client.token(), new BossSiteClient.Result<BossSiteClient.Me>()
                {
                    @Override
                    public void ok(BossSiteClient.Me value)
                    {
                        applyMe(value);
                        if (onChanged != null) onChanged.run();
                    }

                    @Override
                    public void fail(String message, int status, String code) {}
                });
                return;
            case "INSUFFICIENT_POINTS":
                requestFingerprint = "";
                setStatus("积分不足：平台单需要 "
                    + (me == null ? 0 : me.pricing.basePrice) + " 分", C_ERR);
                offerTopUp("可用积分不足",
                    "平台下单需要 " + (me == null ? 0 : me.pricing.basePrice)
                        + " 分（当前可用 " + (me == null ? 0 : me.points.available)
                        + "）。\n可以去官网充值，或从其他区 0 手续费转入。");
                return;
            case "CONSIGNMENT_PAID_ONLY":
                requestFingerprint = "";
                setStatus("代售单仅支持付费积分（活动赠金不可用）", C_ERR);
                offerTopUp("付费积分不足",
                    "代售单只能使用充值/寄售付费积分。\n当前付费积分 "
                        + (me == null ? 0 : me.points.paidAvailable)
                        + (consignmentPrice > 0 ? "，当前每单 " + consignmentPrice + " 积分。" : "。")
                        + "\n可以去官网充值，或从其他区 0 手续费转入。");
                return;
            case "DUPLICATE_ROOM_ORDER":
                requestFingerprint = "";
                setStatus("该频道房间已有进行中的订单，请勿重复下单", C_ERR);
                if (onChanged != null) onChanged.run();
                return;
            case "LAUNCHER_CONCURRENCY_EXCEEDED":
                requestFingerprint = "";
                setStatus(friendly(e.code, e.getMessage()), C_ERR);
                if (onChanged != null) onChanged.run();
                return;
            case "BOSS_CAPACITY_EXHAUSTED":
            case "CONSIGNMENT_FULFILLMENT_UNAVAILABLE":
            case "CONSIGNMENT_UNAVAILABLE":
            case "CONSIGNMENT_CLOSED":
            case "CONSIGNMENT_SUBSCRIPTION_ENABLED":
                requestFingerprint = "";
                setStatus(friendly(e.code, e.getMessage()), C_ERR);
                if (onChanged != null) onChanged.run();
                return;
            case "IDEMPOTENCY_CONFLICT":
                requestFingerprint = "";
                requestId = "";
                setStatus(e.getMessage(), C_ERR);
                return;
            default:
                requestFingerprint = "";
                setStatus("下单失败：" + friendly(e.code, e.getMessage()), C_ERR);
        }
    }

    /** 积分不够时的引导：去充值（App 内）/ 转积分（外链）。 */
    private void offerTopUp(String title, String message)
    {
        NiceDialog.create(activity)
            .title(title)
            .message(message)
            .positive("去充值", () -> BossRechargeDialog.show(activity,
                me == null ? "" : me.qq, () -> { if (onChanged != null) onChanged.run(); }))
            .negative("转积分", this::openTransferLink)
            .create()
            .show();
    }

    private void openTransferLink()
    {
        String url = me == null ? "" : me.links.transfer;
        if (url == null || url.isEmpty())
        {
            Toast.makeText(activity, "暂无转区链接", Toast.LENGTH_SHORT).show();
            return;
        }
        try
        {
            android.content.Intent i = new android.content.Intent(
                android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        }
        catch (Exception ex)
        {
            Toast.makeText(activity, "无法打开浏览器：" + ex.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void applyActive(BossSiteClient.Order o)
    {
        overlay.setVisibility(View.VISIBLE);
        setFieldsEnabled(false);
        maskText.setText(o.stageText.isEmpty() ? "订单执行中…" : o.stageText);
        updateButton(o);
    }

    private void updateButton(BossSiteClient.Order o)
    {
        if (o.canCancel)
        {
            submitBtn.setText("取消订单");
            submitBtn.setAlpha(1f);
        }
        else if (!o.terminal)
        {
            submitBtn.setText("Boss 号已接管");
            submitBtn.setAlpha(0.55f);
        }
        else
        {
            submitBtn.setText("确认下单");
            submitBtn.setAlpha(1f);
        }
    }

    private void setFieldsEnabled(boolean enabled)
    {
        channelSpinner.setEnabled(enabled);
        roomInput.setEnabled(enabled);
        passwordCheck.setEnabled(enabled);
        passwordInput.setEnabled(enabled);
        float a = enabled ? 1f : 0.6f;
        channelSpinner.setAlpha(a);
        roomInput.setAlpha(a);
        passwordCheck.setAlpha(a);
        passwordInput.setAlpha(a);
    }

    private void clearActive()
    {
        activeOrder = null;
        overlay.setVisibility(View.GONE);
        setFieldsEnabled(true);
        submitBtn.setText("确认下单");
        submitBtn.setAlpha(1f);
        requestFingerprint = "";
    }

    private void cancelActive()
    {
        if (activeOrder == null || busy) return;
        if (!activeOrder.canCancel)
        {
            setStatus("Boss 号已成为房主，无法取消", C_ERR);
            return;
        }
        NiceDialog.create(activity)
            .title("取消订单")
            .message("确认取消订单 " + activeOrder.orderId + "？取消后预占积分会立即释放。")
            .positive("取消订单", this::doCancel)
            .negative("再等等", null)
            .create()
            .show();
    }

    private void doCancel()
    {
        busy = true;
        setStatus("正在取消…", C_HINT);
        client.cancelOrder(client.token(), activeOrder.orderId,
            new BossSiteClient.Result<BossSiteClient.Order>()
            {
                @Override
                public void ok(BossSiteClient.Order value)
                {
                    busy = false;
                    clearActive();
                    setStatus("订单已取消，积分已释放", C_HINT);
                    Toast.makeText(activity, "订单已取消", Toast.LENGTH_SHORT).show();
                    if (onChanged != null) onChanged.run();
                }

                @Override
                public void fail(String message, int status, String code)
                {
                    busy = false;
                    if ("ORDER_NOT_CANCELLABLE".equals(code))
                    {
                        setStatus("Boss 号已成为房主，无法取消", C_ERR);
                        pollOnce();
                    }
                    else
                    {
                        setStatus("取消失败：" + friendly(code, message), C_ERR);
                    }
                }
            });
    }

    // ---------- 轮询 ----------

    private void startPolling()
    {
        polling = true;
        pollOnce();
    }

    private void stopPolling()
    {
        polling = false;
        ui.removeCallbacksAndMessages(null);
    }

    private void pollOnce()
    {
        if (activeOrder == null) return;
        client.getOrder(client.token(), activeOrder.orderId,
            new BossSiteClient.Result<BossSiteClient.Order>()
            {
                @Override
                public void ok(BossSiteClient.Order o)
                {
                    activeOrder = o;
                    maskText.setText(o.stageText.isEmpty() ? "订单执行中…" : o.stageText);
                    updateButton(o);
                    setStatus(o.stageText.isEmpty() ? "订单执行中…" : o.stageText,
                        o.terminal ? ("succeeded".equals(o.status) ? C_OK : C_ERR) : C_WARN);
                    if (o.terminal)
                    {
                        stopPolling();
                        finishOrder(o);
                        return;
                    }
                    schedule();
                }

                @Override
                public void fail(String message, int status, String code)
                {
                    if ("ORDER_NOT_FOUND".equals(code))
                    {
                        stopPolling();
                        clearActive();
                        setStatus("订单不存在，已停止跟踪", C_ERR);
                        if (onChanged != null) onChanged.run();
                        return;
                    }
                    schedule();
                }
            });
    }

    private void finishOrder(BossSiteClient.Order o)
    {
        if ("succeeded".equals(o.status))
        {
            String d = o.dungeonName == null || o.dungeonName.isEmpty() ? ""
                : o.dungeonName + (o.difficulty == null || o.difficulty.isEmpty() ? "" : "-" + o.difficulty);
            setStatus("开 Boss 成功" + (d.isEmpty() ? "" : "：" + d)
                + "，实扣 " + o.settledPoints + " 积分", C_OK);
            Toast.makeText(activity, "开 Boss 成功", Toast.LENGTH_SHORT).show();
        }
        else if ("cancelled".equals(o.status))
        {
            setStatus("订单已取消，未扣积分", C_HINT);
        }
        else
        {
            setStatus(o.failureMessage.isEmpty()
                ? "订单未成功，未扣积分" : o.failureMessage, C_ERR);
        }
        clearActive();
        if (onChanged != null) onChanged.run();
    }

    private void schedule()
    {
        if (!polling) return;
        ui.postDelayed(this::pollOnce, POLL_MS);
    }

    // ---------- 工具 ----------

    private String friendly(String code, String message)
    {
        if (code == null) code = "";
        switch (code)
        {
            case "INVALID_PARAMS": return "频道或房间号不合法";
            case "INSUFFICIENT_POINTS": return "积分不足，请先充值或跨区转入";
            case "DUPLICATE_ROOM_ORDER": return "该房间已有进行中订单";
            case "ORDER_NOT_CANCELLABLE": return "Boss 号已成为房主，无法取消";
            case "LAUNCHER_CONCURRENCY_EXCEEDED": return "同时进行中订单已达上限，请等待完成";
            case "BOSS_CAPACITY_EXHAUSTED": return "Boss 号暂忙或今日库存已售罄";
            case "RATE_LIMITED": return message;
            case "ORDER_NOT_FOUND": return "订单不存在";
            case "UNAUTHORIZED": return "登录已失效，请重新登录";
            case "SESSION_REPLACED": return "账号已在其他设备登录登录器";
            case "SERVICE_UNAVAILABLE": return "服务维护中，请稍后重试";
            case "CONSIGNMENT_PRICE_CHANGED": return "代售价格已变动，请确认新价格";
            case "CONSIGNMENT_FIRST_PARTY_AVAILABLE": return "平台已恢复接单，请按平台单下单";
            case "CONSIGNMENT_PAID_ONLY": return "代售单仅支持付费积分（赠金不可用）";
            case "CONSIGNMENT_FULFILLMENT_UNAVAILABLE": return "代售暂时无法履约，请稍后重试";
            case "CONSIGNMENT_UNAVAILABLE": return "当前无可用的代售号";
            case "CONSIGNMENT_CLOSED": return "代售已关闭，请等待平台放量";
            case "CONSIGNMENT_SUBSCRIPTION_ENABLED": return "当前已切换为平台订阅，请稍后重试";
            case "IDEMPOTENCY_CONFLICT": return "下单请求冲突，请重新提交";
            default: return message == null || message.isEmpty() ? "请求失败，请稍后重试" : message;
        }
    }

    private void setStatus(String text, int color)
    {
        status.setText(text);
        status.setTextColor(color);
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private int dp(int v)
    {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
