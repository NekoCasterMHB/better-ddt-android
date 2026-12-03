package com.betterddt.mobile;

import android.content.Context;

import org.json.JSONObject;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;


/**
 * 设置 → Boss 战下单系统（仅第七大道怀旧服）。
 *
 * 未登录：只显示说明 + 「账号注册 / 账号登录」两个大按钮；
 * 注册/登录：QQ 号 + 验证码（注册固定带邀请码 JG8M9VAFMR），成功即记 token；
 * 登录后：说明与登录 UI 全部隐藏，只显示平台放量 + 账户积分，进入 tab 查询一次，不轮询。
 */
public class BossSettingsPanel extends LinearLayout
{
    private static final String REFERRAL_CODE = "JG8M9VAFMR";

    private static final int C_TEXT = 0xFFE6EDF7;
    private static final int C_HINT = 0xFF8FA3BF;
    private static final int C_ERR = 0xFFFF6B6B;
    private static final int C_ACCENT = 0xFF2A6FD6;

    private static final int CARD_TEXT = 0xFFE6EDF7;
    private static final int CARD_MUTED = 0xFF8FA3BF;
    private static final int CARD_BORDER = 0xFF2A3441;
    private static final int CARD_TRACK = 0xFF232B36;
    private static final int CARD_BG = 0xFF1A2029;
    private static final int CARD_BTN = 0xFF232B36;

    private static final int C_SUCCESS = 0xFF66BB6A;
    private static final int C_WARNING = 0xFFE6A23C;
    private static final int C_DANGER = 0xFFF56C6C;
    private static final int C_INFO = 0xFF8FA3BF;

    private static final int MODE_NONE = 0;
    private static final int MODE_LOGIN = 1;
    private static final int MODE_REGISTER = 2;

    private final BossSiteClient client;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout introBox;
    private LinearLayout authBox;
    private EditText qqInput;
    private EditText codeInput;
    private Button sendBtn;
    private TextView actionBtn;

    private LinearLayout accountBox;
    private TextView accountLabel;
    private TextView status;

    private LinearLayout supplyCard;
    private View supplyDot;
    private TextView supplyTitle;
    private TextView supplyQty;
    private TextView giftLine;
    private LinearLayout supplyTrack;
    private View supplyFill;
    private View supplyGap;
    private TextView supplyOrderBtn;
    private BossSiteClient.Supply lastSupply;

    private LinearLayout balanceCard;
    private TextView balanceValue;
    private TextView balanceDetail;

    private int mode = MODE_NONE;
    private boolean busy;
    private boolean shown;
    private int gen;
    private int countGen;

    public BossSettingsPanel(MainActivity activity)
    {
        super(activity);
        client = new BossSiteClient(activity);
        setOrientation(VERTICAL);
        setPadding(dp(20), dp(8), dp(20), dp(12));
        build(activity);
        updateLoginState();
    }

    // ---------- 生命周期（由设置弹窗调用） ----------

    public void onShown()
    {
        shown = true;
        updateLoginState();
        if (client.hasToken()) refresh();
    }

    public void onHidden()
    {
        shown = false;
        hideKeyboard();
    }

    // ---------- 构建界面 ----------

    private void build(MainActivity activity)
    {
        buildIntro(activity);
        buildAuth(activity);

        accountBox = new LinearLayout(activity);
        accountBox.setOrientation(HORIZONTAL);
        accountBox.setGravity(Gravity.CENTER_VERTICAL);

        accountLabel = new TextView(activity);
        accountLabel.setTextColor(C_HINT);
        accountLabel.setTextSize(12);
        accountBox.addView(accountLabel, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView switchBtn = new TextView(activity);
        switchBtn.setText("切换账号");
        switchBtn.setTextColor(C_ACCENT);
        switchBtn.setTextSize(12);
        switchBtn.setPadding(dp(8), dp(4), 0, dp(4));
        switchBtn.setOnClickListener(v ->
        {
            client.clearSession();
            status("");
            updateLoginState();
        });
        accountBox.addView(switchBtn);
        addView(accountBox);

        status = new TextView(activity);
        status.setTextColor(C_HINT);
        status.setTextSize(12);
        status.setPadding(0, dp(3), 0, dp(4));
        status.setVisibility(View.GONE);
        addView(status);

        buildSupplyCard(activity);
        buildBalanceCard(activity);
    }

    /** 未登录首页：系统说明 + 注册/登录两个大按钮 */
    private void buildIntro(MainActivity activity)
    {
        introBox = new LinearLayout(activity);
        introBox.setOrientation(VERTICAL);

        TextView only = new TextView(activity);
        only.setText("仅支持第七大道怀旧服 1~3区");
        only.setTextColor(C_HINT);
        only.setTextSize(12);
        introBox.addView(only);

        TextView desc = new TextView(activity);
        desc.setText("快捷购买boss战房间加速推本，价格实惠");
        desc.setTextColor(C_TEXT);
        desc.setTextSize(14);
        desc.setLineSpacing(dp(3), 1f);
        desc.setPadding(0, dp(6), 0, dp(4));
        introBox.addView(desc);

        giftLine = new TextView(activity);
        giftLine.setTextColor(C_ACCENT);
        giftLine.setTextSize(12);
        giftLine.setPadding(0, 0, 0, dp(12));
        giftLine.setText("注册免费体验");
        introBox.addView(giftLine);

        TextView reg = bigAction(activity, "注册新账户", true);
        reg.setOnClickListener(v -> switchMode(MODE_REGISTER));
        introBox.addView(reg, bigButtonLp(0));

        TextView login = bigAction(activity, "已有账号登录", false);
        login.setOnClickListener(v -> switchMode(MODE_LOGIN));
        introBox.addView(login, bigButtonLp(dp(8)));

        addView(introBox);
    }

    /** 注册 / 登录共用的表单 */
    private void buildAuth(MainActivity activity)
    {
        authBox = new LinearLayout(activity);
        authBox.setOrientation(VERTICAL);
        authBox.setVisibility(View.GONE);

        LinearLayout qqRow = new LinearLayout(activity);
        qqRow.setOrientation(HORIZONTAL);
        qqRow.setGravity(Gravity.CENTER_VERTICAL);

        qqInput = new EditText(activity);
        qqInput.setTextSize(14);
        qqInput.setSingleLine(true);
        qqInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        qqInput.setText(client.qq());
        qqRow.addView(qqInput, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        sendBtn = new Button(activity);
        sendBtn.setText("发送验证码");
        sendBtn.setTextSize(12);
        sendBtn.setAllCaps(false);
        sendBtn.setMinHeight(0);
        sendBtn.setMinimumHeight(0);
        sendBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        sendBtn.setOnClickListener(v -> sendCode());
        qqRow.addView(sendBtn);
        authBox.addView(qqRow);

        codeInput = new EditText(activity);
        codeInput.setTextSize(14);
        codeInput.setSingleLine(true);
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        codeInput.addTextChangedListener(new TextWatcher()
        {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s)
            {
                // 只有登录态才「填满 6 位自动登录」，注册必须手动点按钮
                if (mode == MODE_LOGIN && s.length() == 6 && !busy) submit();
            }
        });
        authBox.addView(codeInput);

        actionBtn = bigAction(activity, "登录", true);
        actionBtn.setOnClickListener(v -> submit());
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        actionLp.topMargin = dp(6);
        authBox.addView(actionBtn, actionLp);

        TextView back = new TextView(activity);
        back.setText("返回");
        back.setTextColor(C_HINT);
        back.setTextSize(12);
        back.setGravity(Gravity.CENTER);
        back.setPadding(0, dp(10), 0, dp(2));
        back.setOnClickListener(v -> showIntro());
        authBox.addView(back);

        addView(authBox);
    }

    private void buildSupplyCard(MainActivity activity)
    {
        supplyCard = card(activity);
        supplyCard.setVisibility(View.GONE);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        supplyDot = new View(activity);
        row.addView(supplyDot, new LinearLayout.LayoutParams(dp(8), dp(8)));

        supplyTitle = new TextView(activity);
        supplyTitle.setTextColor(CARD_TEXT);
        supplyTitle.setTypeface(Typeface.DEFAULT_BOLD);
        supplyTitle.setTextSize(15);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = dp(8);
        row.addView(supplyTitle, titleLp);

        supplyCard.addView(row);

        supplyQty = new TextView(activity);
        supplyQty.setTextColor(CARD_MUTED);
        supplyQty.setTextSize(13);
        LinearLayout.LayoutParams qtyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qtyLp.topMargin = dp(6);
        qtyLp.leftMargin = dp(16);
        supplyCard.addView(supplyQty, qtyLp);

        supplyTrack = new LinearLayout(activity);
        supplyTrack.setOrientation(HORIZONTAL);
        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(CARD_TRACK);
        trackBg.setCornerRadius(dp(3));
        supplyTrack.setBackground(trackBg);

        supplyFill = new View(activity);
        GradientDrawable fillBg = new GradientDrawable();
        fillBg.setColor(C_SUCCESS);
        fillBg.setCornerRadius(dp(3));
        supplyFill.setBackground(fillBg);
        supplyFill.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.MATCH_PARENT, 0f));
        supplyTrack.addView(supplyFill);

        supplyGap = new View(activity);
        supplyGap.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.MATCH_PARENT, 100f));
        supplyTrack.addView(supplyGap);

        LinearLayout barRow = new LinearLayout(activity);
        barRow.setOrientation(HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout trackWrap = new LinearLayout(activity);
        trackWrap.setOrientation(VERTICAL);
        trackWrap.setGravity(Gravity.CENTER_VERTICAL);
        trackWrap.addView(supplyTrack, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));
        barRow.addView(trackWrap, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        supplyOrderBtn = new TextView(activity);
        supplyOrderBtn.setText("立即下单");
        supplyOrderBtn.setTextSize(12);
        supplyOrderBtn.setTextColor(Color.WHITE);
        supplyOrderBtn.setTypeface(Typeface.DEFAULT_BOLD);
        supplyOrderBtn.setGravity(Gravity.CENTER);
        GradientDrawable orderBg = new GradientDrawable();
        orderBg.setColor(C_ACCENT);
        orderBg.setCornerRadius(dp(6));
        supplyOrderBtn.setBackground(orderBg);
        supplyOrderBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        supplyOrderBtn.setOnClickListener(v -> openOrderDialog());
        LinearLayout.LayoutParams orderLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        orderLp.leftMargin = dp(10);
        barRow.addView(supplyOrderBtn, orderLp);

        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(10);
        supplyCard.addView(barRow, barLp);

        addView(supplyCard);
    }

    private void buildBalanceCard(MainActivity activity)
    {
        balanceCard = card(activity);
        balanceCard.setVisibility(View.GONE);

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = new TextView(activity);
        label.setText("账户积分");
        label.setTextColor(CARD_MUTED);
        label.setTextSize(13);
        head.addView(label, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView recharge = new TextView(activity);
        recharge.setText("充值");
        recharge.setTextColor(C_ACCENT);
        recharge.setTextSize(12);
        recharge.setPadding(dp(8), dp(2), 0, dp(2));
        recharge.setOnClickListener(v ->
            BossRechargeDialog.show((MainActivity) getContext(), this::refresh));
        head.addView(recharge);
        balanceCard.addView(head);

        balanceValue = new TextView(activity);
        balanceValue.setTextColor(CARD_TEXT);
        balanceValue.setTypeface(Typeface.DEFAULT_BOLD);
        balanceValue.setTextSize(22);
        balanceValue.setText("—");
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        valueLp.topMargin = dp(2);
        balanceCard.addView(balanceValue, valueLp);

        balanceDetail = new TextView(activity);
        balanceDetail.setTextColor(CARD_MUTED);
        balanceDetail.setTextSize(12);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailLp.topMargin = dp(2);
        balanceCard.addView(balanceDetail, detailLp);

        addView(balanceCard);
    }

    private LinearLayout card(Context ctx)
    {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_BG);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), CARD_BORDER);
        box.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        box.setLayoutParams(lp);
        return box;
    }

    /**
     * 大按钮用 TextView 而不是 Button：NiceDialog 会给所有 Button 重设背景，
     * 自定义配色会被覆盖。
     */
    private TextView bigAction(Context ctx, String text, boolean primary)
    {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextSize(16);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setClickable(true);
        b.setFocusable(true);
        int normal = primary ? C_ACCENT : CARD_BTN;
        int pressed = primary ? 0xFF245FB8 : 0xFF2C3644;
        GradientDrawable n = new GradientDrawable();
        n.setColor(normal);
        n.setCornerRadius(dp(8));
        if (!primary) n.setStroke(dp(1), CARD_BORDER);
        GradientDrawable p = new GradientDrawable();
        p.setColor(pressed);
        p.setCornerRadius(dp(8));
        if (!primary) p.setStroke(dp(1), CARD_BORDER);
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, p);
        states.addState(new int[0], n);
        b.setBackground(states);
        b.setTextColor(Color.WHITE);
        return b;
    }

    private void setActionEnabled(boolean enabled)
    {
        actionBtn.setEnabled(enabled);
        actionBtn.setAlpha(enabled ? 1f : 0.6f);
    }

    private LinearLayout.LayoutParams bigButtonLp(int topMargin)
    {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.topMargin = topMargin;
        return lp;
    }

    // ---------- 模式切换 ----------

    private void showIntro()
    {
        mode = MODE_NONE;
        introBox.setVisibility(View.VISIBLE);
        authBox.setVisibility(View.GONE);
        status("");
        hideKeyboard();
    }

    private void switchMode(int next)
    {
        mode = next;
        introBox.setVisibility(View.GONE);
        authBox.setVisibility(View.VISIBLE);
        status("");
        boolean reg = next == MODE_REGISTER;
        if (reg && qqInput.getText().toString().trim().equals(client.qq()))
        {
            // 注册是新账号，不沿用已登录过的 QQ
            qqInput.setText("");
        }
        qqInput.setHint(reg ? "QQ 号（用于注册新账号）" : "QQ 号（站内注册账号）");
        codeInput.setHint(reg ? "6 位验证码" : "6 位验证码（填满自动登录）");
        actionBtn.setText(reg ? "注册" : "登录");
        sendBtn.setText("发送验证码");
        sendBtn.setEnabled(true);
        countGen++;
        codeInput.setText("");
    }

    // ---------- 注册 / 登录 ----------

    private void sendCode()
    {
        final String qq = qqInput.getText().toString().trim();
        if (!validQq(qq))
        {
            status("请输入 5~12 位 QQ 号", C_ERR);
            return;
        }
        busy = true;
        sendBtn.setEnabled(false);
        status("正在发送验证码…", C_HINT);
        client.sendCode(qq, mode == MODE_REGISTER ? "register" : "login",
            new BossSiteClient.Result<String>()
            {
                @Override
                public void ok(String value)
                {
                    busy = false;
                    status("验证码已发送到 QQ " + qq + "，请查看", C_SUCCESS);
                    countdown(60);
                }

                @Override
                public void fail(String message, int code)
                {
                    busy = false;
                    sendBtn.setEnabled(true);
                    status("发送失败：" + friendly(message), C_ERR);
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
        if (mine != countGen || mode == MODE_NONE) return;
        if (seconds <= 0)
        {
            sendBtn.setText("发送验证码");
            sendBtn.setEnabled(true);
            return;
        }
        sendBtn.setText("重新发送（" + seconds + "s）");
        ui.postDelayed(() -> countdownTick(seconds - 1, mine), 1000);
    }

    private void submit()
    {
        final String qq = qqInput.getText().toString().trim();
        final String code = codeInput.getText().toString().trim();
        if (!validQq(qq))
        {
            status("请输入 5~12 位 QQ 号", C_ERR);
            return;
        }
        if (code.length() != 6)
        {
            status("请输入 6 位验证码", C_ERR);
            return;
        }
        final boolean reg = mode == MODE_REGISTER;
        busy = true;
        setActionEnabled(false);
        status(reg ? "正在注册…" : "正在登录…", C_HINT);

        BossSiteClient.Result<String> cb = new BossSiteClient.Result<String>()
        {
            @Override
            public void ok(String token)
            {
                busy = false;
                setActionEnabled(true);
                client.saveSession(token, qq);
                if (reg) client.markNewUser();
                codeInput.setText("");
                hideKeyboard();
                status("");
                updateLoginState();
                if (shown) refresh();
                if (reg) showNewUserHint();
            }

            @Override
            public void fail(String message, int code)
            {
                busy = false;
                setActionEnabled(true);
                String msg = friendly(message);
                if (reg && ("ACCOUNT_ALREADY_REGISTERED".equals(message)
                    || message.contains("已注册")))
                {
                    msg = "该 QQ 已注册，请直接登录";
                }
                status((reg ? "注册失败：" : "登录失败：") + msg, C_ERR);
            }
        };
        if (reg) client.register(qq, code, REFERRAL_CODE, cb);
        else client.login(qq, code, cb);
    }

    private String friendly(String msg)
    {
        if (msg == null) return "未知错误";
        switch (msg)
        {
            case "ACCOUNT_ALREADY_REGISTERED":
                return "该 QQ 已注册，请直接登录";
            case "AUTH_QQ_INVALID":
                return "QQ 号格式无效";
            case "VERIFICATION_PURPOSE_MISMATCH":
                return "验证码用途不匹配，请重新获取";
            case "REFERRAL_BIND_CONFLICT":
                return "该账号已绑定其他邀请关系";
            case "REFERRAL_CODE_INVALID":
                return "邀请码无效";
            case "AFFILIATE_CAMPAIGN_INACTIVE":
                return "注册活动暂不可用，请稍后再试";
            default:
                return msg;
        }
    }

    private boolean validQq(String qq)
    {
        return qq.matches("^[1-9][0-9]{4,11}$");
    }

    private void updateLoginState()
    {
        boolean on = client.hasToken();
        introBox.setVisibility(on ? View.GONE : View.VISIBLE);
        authBox.setVisibility(View.GONE);
        mode = MODE_NONE;
        accountBox.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on)
        {
            String qq = client.qq();
            accountLabel.setText(qq.isEmpty() ? "已登录" : "已登录 QQ " + qq);
        }
        else
        {
            supplyCard.setVisibility(View.GONE);
            balanceCard.setVisibility(View.GONE);
        }
    }

    // ---------- 数据查询（进 tab / 登录成功各一次） ----------

    private void refresh()
    {
        final int my = ++gen;
        status("正在刷新…", C_HINT);
        client.fetchPoints(client.token(), new BossSiteClient.Result<BossSiteClient.Balance>()
        {
            @Override
            public void ok(BossSiteClient.Balance value)
            {
                if (my != gen || !shown) return;
                if ("正在刷新…".contentEquals(status.getText())) status("");
                balanceCard.setVisibility(View.VISIBLE);
                balanceValue.setText(String.valueOf(value.available));
                balanceDetail.setText("可用 " + value.available + " · 总余额 " + value.settled
                    + " · 订单预占 " + value.held);
            }

            @Override
            public void fail(String message, int code)
            {
                if (my != gen || !shown) return;
                if (code == 401)
                {
                    client.clearSession();
                    updateLoginState();
                    status("登录已过期，请重新登录", C_ERR);
                }
                else
                {
                    status("余额查询失败：" + message, C_ERR);
                }
            }
        });
        client.fetchAvailability(new BossSiteClient.Result<BossSiteClient.Supply>()
        {
            @Override
            public void ok(BossSiteClient.Supply value)
            {
                if (my != gen || !shown) return;
                supplyCard.setVisibility(View.VISIBLE);
                setSupply(value);
            }

            @Override
            public void fail(String message, int code)
            {
                if (my != gen || !shown) return;
                BossSiteClient.Supply s = new BossSiteClient.Supply();
                s.state = "FAULT";
                s.title = "服务暂时异常";
                s.desc = message;
                s.tone = "danger";
                supplyCard.setVisibility(View.VISIBLE);
                setSupply(s);
            }
        });
    }

    private void setSupply(BossSiteClient.Supply s)
    {
        lastSupply = s;
        supplyDot.setBackground(dot(s.tone));

        boolean qty = s.showQuantity && s.remaining != null && s.total != null;
        int p = Math.max(0, Math.min(100, s.percent));
        int numColor = p > 30 ? CARD_TEXT : p >= 10 ? C_WARNING : C_DANGER;

        if (qty)
        {
            // 标题：当前时段boss号（18:00~24:00）
            String head = "当前时段boss号";
            String slot = "（" + currentSlot() + "）";
            SpannableStringBuilder t = new SpannableStringBuilder(head + slot);
            t.setSpan(new ForegroundColorSpan(CARD_MUTED), head.length(), t.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            t.setSpan(new RelativeSizeSpan(0.78f), head.length(), t.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            supplyTitle.setText(t);

            // 余量 59 / 157：标签灰色，数字加粗按余量比例变色
            String label = "余量 ";
            String num = String.valueOf(s.remaining);
            String tail = " / " + s.total;
            SpannableStringBuilder q = new SpannableStringBuilder(label + num + tail);
            int st = label.length();
            int en = st + num.length();
            q.setSpan(new StyleSpan(Typeface.BOLD), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            q.setSpan(new ForegroundColorSpan(numColor), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            q.setSpan(new RelativeSizeSpan(1.15f), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            supplyQty.setText(q);
            supplyQty.setVisibility(View.VISIBLE);
        }
        else
        {
            supplyTitle.setText(s.title);
            supplyQty.setVisibility(View.GONE);
        }

        supplyTrack.setVisibility(qty ? View.VISIBLE : View.GONE);
        if (qty)
        {
            LinearLayout.LayoutParams fillLp = (LinearLayout.LayoutParams) supplyFill.getLayoutParams();
            fillLp.weight = p;
            supplyFill.setLayoutParams(fillLp);
            LinearLayout.LayoutParams gapLp = (LinearLayout.LayoutParams) supplyGap.getLayoutParams();
            gapLp.weight = 100 - p;
            supplyGap.setLayoutParams(gapLp);
            GradientDrawable fillBg = new GradientDrawable();
            fillBg.setColor(p > 30 ? C_SUCCESS : p >= 10 ? C_WARNING : C_DANGER);
            fillBg.setCornerRadius(dp(3));
            supplyFill.setBackground(fillBg);
        }

        boolean canOrder = qty && s.remaining > 0;
        supplyOrderBtn.setEnabled(canOrder);
        supplyOrderBtn.setAlpha(canOrder ? 1f : 0.5f);
        supplyOrderBtn.setClickable(true);
    }

    /** 北京时间当前时段：0-8 / 8-18 / 18-24 */
    private String currentSlot()
    {
        java.util.Calendar c = java.util.Calendar.getInstance(
            java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        int h = c.get(java.util.Calendar.HOUR_OF_DAY);
        if (h < 8) return "00:00~08:00";
        if (h < 18) return "08:00~18:00";
        return "18:00~24:00";
    }

    /** 新注册用户首次登录提示：赠送积分有 1~3 分钟延迟 */
    private void showNewUserHint()
    {
        if (!client.consumeNewUser()) return;
        NiceDialog.create(getContext())
            .title("注册成功")
            .message("新账号注册成功，赠送积分有 1~3 分钟延迟，到账后会自动显示在「账户积分」里。")
            .positive("知道了", null)
            .create()
            .show();
    }

    /** 立即下单：弹 Boss 战下单框 */
    private void openOrderDialog()
    {
        if (!client.hasToken()) return;
        BossOrderDialog.show((MainActivity) getContext(), lastSupply, this::refresh);
    }

    private GradientDrawable dot(String tone)
    {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor("success".equals(tone) ? C_SUCCESS
            : "warning".equals(tone) ? C_WARNING
            : "danger".equals(tone) ? C_DANGER : C_INFO);
        return d;
    }

    // ---------- 小工具 ----------

    private void status(String text, int color)
    {
        status.setText(text);
        status.setTextColor(color);
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void status(String text)
    {
        status(text, C_HINT);
    }

    private void hideKeyboard()
    {
        try
        {
            InputMethodManager imm = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }
        catch (Exception ignored) {}
    }

    private int dp(int v)
    {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
