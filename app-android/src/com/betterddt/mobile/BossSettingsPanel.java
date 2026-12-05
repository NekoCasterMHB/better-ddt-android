package com.betterddt.mobile;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 设置 → Boss 战下单（Open API v1）
 *
 * 未登录：区服三选一 + 「注册新账户 / 已有账号登录」（两者都走 auth/login，注册需手动提交）。
 * 登录后：账号卡（可用积分 + 充值）、在途订单/单价、平台余量进度条（官网公开接口，60s 刷新）、
 *        下单/历史订单/转积分、进行中订单卡片（可取消）、区服群号 footer。
 */
public class BossSettingsPanel extends LinearLayout
{
    private static final int C_TEXT = 0xFFE6EDF7;
    private static final int C_HINT = 0xFF8FA3BF;
    private static final int C_ERR = 0xFFFF6B6B;
    private static final int C_OK = 0xFF66BB6A;
    private static final int C_WARN = 0xFFE6A23C;
    private static final int C_ACCENT = 0xFF2A6FD6;
    private static final int C_RED = 0xFFC0392B;

    private static final int CARD_TEXT = 0xFFE6EDF7;
    private static final int CARD_MUTED = 0xFF8FA3BF;
    private static final int CARD_BORDER = 0xFF2A3441;
    private static final int CARD_TRACK = 0xFF232B36;
    private static final int CARD_BG = 0xFF1A2029;
    private static final int CARD_BTN = 0xFF232B36;

    private static final int MODE_NONE = 0;
    private static final int MODE_LOGIN = 1;
    private static final int MODE_REGISTER = 2;

    private static final long AUTO_REFRESH_MS = 60000;

    private final BossSiteClient client;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView zoneRefresh;
    private android.widget.Spinner zoneSpinner;
    private boolean zoneInit;
    private boolean zoneUserPick;

    private LinearLayout introBox;
    private LinearLayout authBox;
    private EditText qqInput;
    private EditText codeInput;
    private Button sendBtn;
    private TextView actionBtn;
    private TextView authTitle;

    private LinearLayout accountBox;
    private TextView accountLabel;
    private TextView status;

    private LinearLayout balanceCard;
    private TextView balanceLabel;
    private TextView balanceValue;
    private TextView balanceSub;
    private TextView rechargeBtn;

    private LinearLayout supplyCard;
    private View supplyDot;
    private TextView supplyTitle;
    private TextView supplyQty;
    private TextView supplyRemain;
    private TextView consHint;
    private LinearLayout supplyTrack;
    private View supplyFill;
    private View supplyGap;
    private TextView orderBtn;
    private TextView lackHint;

    private LinearLayout actionRow;
    private LinearLayout activeBox;
    private LinearLayout activeList;
    private LinearLayout footer;

    private BossSiteClient.Me me;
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
        autoRefresh = () ->
        {
            if (!shown) return;
            if (client.hasToken()) refreshAll(false);
            ui.postDelayed(autoRefresh, AUTO_REFRESH_MS);
        };
    }

    // ---------- 生命周期 ----------

    public void onShown()
    {
        shown = true;
        updateLoginState();
        if (client.hasToken()) refreshAll(true);
        ui.removeCallbacks(autoRefresh);
        ui.postDelayed(autoRefresh, AUTO_REFRESH_MS);
    }

    public void onHidden()
    {
        shown = false;
        ui.removeCallbacks(autoRefresh);
        hideKeyboard();
    }

    private Runnable autoRefresh;

    // ---------- 构建 ----------

    private void build(MainActivity activity)
    {
        TextView desc = new TextView(activity);
        desc.setText("仅支持第七大道怀旧服；先选区服再登录（新 QQ 的体验积分会发到所选区服）");
        desc.setTextColor(C_HINT);
        desc.setTextSize(12);
        desc.setLineSpacing(dp(2), 1f);
        desc.setPadding(0, dp(2), 0, dp(8));
        addView(desc);

        LinearLayout zoneRow = new LinearLayout(activity);
        zoneRow.setOrientation(LinearLayout.HORIZONTAL);
        zoneRow.setGravity(Gravity.CENTER_VERTICAL);

        zoneSpinner = new android.widget.Spinner(activity);
        android.widget.ArrayAdapter<String> zoneAdapter = new android.widget.ArrayAdapter<>(
            activity, android.R.layout.simple_spinner_item,
            new String[]{"1-3 合区", "4 区", "5 区"});
        zoneAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        zoneSpinner.setAdapter(zoneAdapter);
        zoneSpinner.setSelection(zoneIndex(client.zone()));
        zoneSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener()
        {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                       int position, long id)
            {
                // 只有用户手动选择才切区，忽略 Spinner 初始化/回填触发的回调
                if (!zoneUserPick) return;
                zoneUserPick = false;
                String z = BossSiteClient.ZONES[position];
                if (!z.equals(client.zone())) switchZone(z);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        zoneSpinner.setOnTouchListener((v, e) ->
        {
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN)
            {
                zoneUserPick = true;
            }
            return false;
        });
        zoneRow.addView(zoneSpinner, new LinearLayout.LayoutParams(
            0, dp(40), 1f));

        zoneRefresh = new TextView(activity);
        zoneRefresh.setText("刷新");
        zoneRefresh.setTextColor(C_ACCENT);
        zoneRefresh.setTextSize(12);
        zoneRefresh.setPadding(dp(12), dp(8), 0, dp(8));
        zoneRefresh.setOnClickListener(v ->
        {
            if (client.hasToken()) refreshAll(true);
            else toast("登录后可刷新");
        });
        zoneRow.addView(zoneRefresh);
        addView(zoneRow);
        zoneInit = true;

        // 未登录：注册 / 登录两个入口
        introBox = new LinearLayout(activity);
        introBox.setOrientation(VERTICAL);
        TextView introHint = new TextView(activity);
        introHint.setText("注册和登录都用 QQ 邮箱验证码；新 QQ 首次登录会在当前区服建号并发放体验积分。");
        introHint.setTextColor(C_TEXT);
        introHint.setTextSize(13);
        introHint.setLineSpacing(dp(2), 1f);
        introHint.setPadding(0, dp(10), 0, dp(12));
        introBox.addView(introHint);

        TextView reg = bigAction(activity, "注册新账户", true);
        reg.setOnClickListener(v -> switchMode(MODE_REGISTER));
        introBox.addView(reg, bigLp(0));

        TextView login = bigAction(activity, "已有账号登录", false);
        login.setOnClickListener(v -> switchMode(MODE_LOGIN));
        introBox.addView(login, bigLp(dp(8)));
        addView(introBox);

        // 认证表单
        authBox = new LinearLayout(activity);
        authBox.setOrientation(VERTICAL);
        authBox.setVisibility(View.GONE);
        authTitle = new TextView(activity);
        authTitle.setTextColor(C_TEXT);
        authTitle.setTextSize(14);
        authTitle.setTypeface(Typeface.DEFAULT_BOLD);
        authTitle.setPadding(0, dp(6), 0, dp(4));
        authBox.addView(authTitle);

        LinearLayout qqRow = new LinearLayout(activity);
        qqRow.setOrientation(HORIZONTAL);
        qqRow.setGravity(Gravity.CENTER_VERTICAL);
        qqInput = new EditText(activity);
        qqInput.setHint("QQ 号（5~12 位数字）");
        qqInput.setTextSize(14);
        qqInput.setSingleLine(true);
        qqInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        qqInput.setText(client.qq());
        qqRow.addView(qqInput, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sendBtn = new Button(activity);
        sendBtn.setText("获取验证码");
        sendBtn.setTextSize(12);
        sendBtn.setAllCaps(false);
        sendBtn.setMinHeight(0);
        sendBtn.setMinimumHeight(0);
        sendBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        sendBtn.setOnClickListener(v -> sendCode());
        qqRow.addView(sendBtn);
        authBox.addView(qqRow);

        codeInput = new EditText(activity);
        codeInput.setHint("6 位验证码");
        codeInput.setTextSize(14);
        codeInput.setSingleLine(true);
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        codeInput.addTextChangedListener(new TextWatcher()
        {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s)
            {
                // 登录模式填满 6 位自动提交；注册模式必须手动点
                if (mode == MODE_LOGIN && s.length() == 6 && !busy) login();
            }
        });
        authBox.addView(codeInput);

        actionBtn = bigAction(activity, "登录", true);
        actionBtn.setOnClickListener(v -> login());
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

        // 已登录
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
            // 先在本机清 Token，再把旧 Token 交给后台吊销（网络失败不影响切号）
            final String oldToken = client.token();
            client.clearSession();
            if (!oldToken.isEmpty()) client.revokeToken(oldToken);
            me = null;
            codeInput.setText("");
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

        buildCards(activity);
        buildActions(activity);
        buildActiveOrders(activity);
        buildFooter(activity);
    }

    /** 平台余量在左，可用积分在右，各占一半 */
    private void buildCards(MainActivity activity)
    {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        buildSupplyCard(activity);
        buildBalanceCard(activity);
        // 平台余量 2/3，可用积分 1/3
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 2f);
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        right.leftMargin = dp(8);
        row.addView(supplyCard, left);
        row.addView(balanceCard, right);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(8);
        addView(row, rowLp);
        supplyCard.setVisibility(View.GONE);
        balanceCard.setVisibility(View.GONE);
    }

    private void buildBalanceCard(MainActivity activity)
    {
        balanceCard = card(activity, false);

        balanceLabel = new TextView(activity);
        balanceLabel.setText("可用积分");
        balanceLabel.setTextColor(CARD_MUTED);
        balanceLabel.setTextSize(12);
        balanceCard.addView(balanceLabel);

        balanceValue = new TextView(activity);
        balanceValue.setTextColor(CARD_TEXT);
        balanceValue.setTypeface(Typeface.DEFAULT_BOLD);
        balanceValue.setTextSize(20);
        balanceValue.setText("—");
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        valueLp.topMargin = dp(2);
        balanceCard.addView(balanceValue, valueLp);

        balanceSub = new TextView(activity);
        balanceSub.setTextColor(CARD_MUTED);
        balanceSub.setTextSize(10);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        balanceCard.addView(balanceSub, subLp);

        // 把充值按钮压到卡片底部，与左侧「下单」同一水平线
        View spacer = new View(activity);
        balanceCard.addView(spacer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        rechargeBtn = new TextView(activity);
        rechargeBtn.setText("充值");
        rechargeBtn.setTextSize(12);
        rechargeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        rechargeBtn.setTextColor(Color.WHITE);
        rechargeBtn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_RED);
        bg.setCornerRadius(dp(6));
        rechargeBtn.setBackground(bg);
        rechargeBtn.setOnClickListener(v ->
            BossRechargeDialog.show((MainActivity) getContext(),
                me == null ? "" : me.qq, () -> refreshAll(false)));
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        rbLp.topMargin = dp(8);
        balanceCard.addView(rechargeBtn, rbLp);
    }

    private void buildSupplyCard(MainActivity activity)
    {
        supplyCard = card(activity, false);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        supplyDot = new View(activity);
        row.addView(supplyDot, new LinearLayout.LayoutParams(dp(8), dp(8)));
        supplyTitle = new TextView(activity);
        supplyTitle.setTextColor(CARD_TEXT);
        supplyTitle.setTypeface(Typeface.DEFAULT_BOLD);
        supplyTitle.setTextSize(13);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = dp(8);
        row.addView(supplyTitle, titleLp);
        supplyCard.addView(row);

        supplyQty = new TextView(activity);
        supplyQty.setTextColor(CARD_MUTED);
        supplyQty.setTextSize(12);
        LinearLayout.LayoutParams qtyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qtyLp.topMargin = dp(4);
        qtyLp.leftMargin = dp(16);
        supplyCard.addView(supplyQty, qtyLp);

        supplyTrack = new LinearLayout(activity);
        supplyTrack.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(CARD_TRACK);
        trackBg.setCornerRadius(dp(3));
        supplyTrack.setBackground(trackBg);
        supplyFill = new View(activity);
        GradientDrawable fillBg = new GradientDrawable();
        fillBg.setColor(C_OK);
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
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        barRow.addView(supplyTrack, new LinearLayout.LayoutParams(0, dp(6), 1f));

        supplyRemain = new TextView(activity);
        supplyRemain.setTextColor(CARD_MUTED);
        supplyRemain.setTextSize(11);
        supplyRemain.setVisibility(View.GONE);
        LinearLayout.LayoutParams remainLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        remainLp.leftMargin = dp(8);
        barRow.addView(supplyRemain, remainLp);

        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(8);
        supplyCard.addView(barRow, barLp);

        consHint = new TextView(activity);
        consHint.setText("付费积分下单已开启");
        consHint.setTextColor(0xFF5B9BFF);
        consHint.setTextSize(11);
        consHint.setTypeface(Typeface.DEFAULT_BOLD);
        consHint.setVisibility(View.GONE);
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chLp.topMargin = dp(4);
        supplyCard.addView(consHint, chLp);

        orderBtn = new TextView(activity);
        orderBtn.setText("下单");
        orderBtn.setTextSize(12);
        orderBtn.setTextColor(Color.WHITE);
        orderBtn.setTypeface(Typeface.DEFAULT_BOLD);
        orderBtn.setGravity(Gravity.CENTER);
        GradientDrawable orderBg = new GradientDrawable();
        orderBg.setColor(C_ACCENT);
        orderBg.setCornerRadius(dp(6));
        orderBtn.setBackground(orderBg);
        orderBtn.setOnClickListener(v -> openOrder());
        LinearLayout.LayoutParams orderLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        orderLp.topMargin = dp(8);
        supplyCard.addView(orderBtn, orderLp);

        lackHint = new TextView(activity);
        lackHint.setTextColor(C_ERR);
        lackHint.setTextSize(11);
        lackHint.setPadding(0, dp(6), 0, 0);
        lackHint.setVisibility(View.GONE);
        supplyCard.addView(lackHint);

        // 进度条不显示时（缺总量）也保留标题与状态
        supplyTrack.setVisibility(View.GONE);
    }

    private void buildActions(MainActivity activity)
    {
        actionRow = new LinearLayout(activity);
        actionRow.setOrientation(HORIZONTAL);
        TextView history = bigAction(activity, "历史订单", false);
        history.setOnClickListener(v -> BossHistoryDialog.show((MainActivity) getContext()));
        TextView transfer = bigAction(activity, "转积分", false);
        transfer.setOnClickListener(v -> openLink(false));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        tLp.leftMargin = dp(8);
        actionRow.addView(history, hLp);
        actionRow.addView(transfer, tLp);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(10);
        addView(actionRow, rowLp);
    }

    private void buildActiveOrders(MainActivity activity)
    {
        activeBox = new LinearLayout(activity);
        activeBox.setOrientation(VERTICAL);
        activeBox.setVisibility(View.GONE);
        TextView title = new TextView(activity);
        title.setText("进行中订单");
        title.setTextColor(C_TEXT);
        title.setTextSize(14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        activeBox.addView(title);
        activeList = new LinearLayout(activity);
        activeList.setOrientation(VERTICAL);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        listLp.topMargin = dp(4);
        activeBox.addView(activeList, listLp);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = dp(12);
        addView(activeBox, boxLp);
    }

    private void buildFooter(MainActivity activity)
    {
        footer = new LinearLayout(activity);
        footer.setOrientation(VERTICAL);
        footer.setPadding(0, dp(14), 0, 0);
        TextView group = new TextView(activity);
        group.setTextColor(0xFF6B7A90);
        group.setTextSize(11);
        group.setLineSpacing(dp(2), 1f);
        footer.addView(group);
        TextView qq = new TextView(activity);
        qq.setText("充值问题联系 QQ：1092377056");
        qq.setTextColor(0xFF6B7A90);
        qq.setTextSize(11);
        qq.setPadding(0, dp(4), 0, 0);
        footer.addView(qq);
        addView(footer);
        updateFooter();
    }

    private void updateFooter()
    {
        View v = getChildAt(getChildCount() - 1);
        if (footer == null || footer.getChildCount() == 0) return;
        TextView group = (TextView) footer.getChildAt(0);
        String z = client.zone();
        if ("4".equals(z)) group.setText("boss4区 群号：1063546388");
        else if ("5".equals(z)) group.setText("boss5区 群号：1049370543");
        else group.setText("boss123区 群号：1081436195");
    }

    // ---------- 区服 ----------

    private void switchZone(String zone)
    {
        if (zone.equals(client.zone())) return;
        client.setZone(zone);
        paintZones();
        updateFooter();
        me = null;
        if (client.hasToken()) refreshAll(true);
        else status("已切换到 " + BossSiteClient.zoneLabel(zone) + "，登录后生效", C_HINT);
    }

    private int zoneIndex(String zone)
    {
        for (int i = 0; i < BossSiteClient.ZONES.length; i++)
        {
            if (BossSiteClient.ZONES[i].equals(zone)) return i;
        }
        return 0;
    }

    private void paintZones()
    {
        if (zoneSpinner == null) return;
        int idx = zoneIndex(client.zone());
        if (zoneSpinner.getSelectedItemPosition() != idx)
        {
            boolean old = zoneInit;
            zoneInit = false;
            zoneSpinner.setSelection(idx);
            zoneInit = old;
        }
    }

    // ---------- 登录 ----------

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
        authTitle.setText(reg ? "注册新账户（" + BossSiteClient.zoneLabel(client.zone()) + "）"
            : "账号登录（" + BossSiteClient.zoneLabel(client.zone()) + "）");
        actionBtn.setText(reg ? "注册" : "登录");
        sendBtn.setText("获取验证码");
        sendBtn.setEnabled(true);
        countGen++;
        codeInput.setText("");
    }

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
        client.sendCode(qq, new BossSiteClient.Result<String>()
        {
            @Override
            public void ok(String value)
            {
                busy = false;
                status("验证码已发送到 " + qq + "@qq.com 邮箱，请查看", C_OK);
                countdown(60);
            }

            @Override
            public void fail(String message, int code, String errorCode)
            {
                busy = false;
                sendBtn.setEnabled(true);
                status("发送失败：" + friendly(errorCode, message), C_ERR);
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
        final boolean reg = mode == MODE_REGISTER;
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
        busy = true;
        actionBtn.setEnabled(false);
        actionBtn.setAlpha(0.6f);
        status(reg ? "正在注册…" : "正在登录…", C_HINT);
        client.login(qq, code, referralCode(), new BossSiteClient.Result<String>()
        {
            @Override
            public void ok(String token)
            {
                busy = false;
                actionBtn.setEnabled(true);
                actionBtn.setAlpha(1f);
                client.saveSession(token, qq);
                codeInput.setText("");
                hideKeyboard();
                status(reg ? "注册成功，正在开通当前区服…" : "", C_OK);
                updateLoginState();
                refreshAll(true);
            }

            @Override
            public void fail(String message, int code, String errorCode)
            {
                busy = false;
                actionBtn.setEnabled(true);
                actionBtn.setAlpha(1f);
                status((reg ? "注册失败：" : "登录失败：") + friendly(errorCode, message), C_ERR);
            }
        });
    }

    private boolean validQq(String qq)
    {
        return qq.matches("^[1-9][0-9]{4,11}$");
    }

    /** 邀请码：filesDir/boss_referral.txt → assets/boss_referral.txt → 空 */
    private String referralCode()
    {
        try
        {
            File f = new File(getContext().getFilesDir(), "boss_referral.txt");
            if (f.exists())
            {
                byte[] b = new byte[(int) Math.min(f.length(), 256)];
                try (FileInputStream in = new FileInputStream(f))
                {
                    int n = in.read(b);
                    if (n > 0) return new String(b, 0, n, "UTF-8").trim();
                }
            }
        }
        catch (Exception ignored) {}
        try (InputStream in = getContext().getAssets().open("boss_referral.txt"))
        {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8").trim();
        }
        catch (Exception ignored) {}
        return "";
    }

    // ---------- 刷新 ----------

    private void refreshAll(boolean manual)
    {
        if (!client.hasToken()) return;
        final int my = ++gen;
        final String reqZone = client.zone();
        if (manual) status("正在刷新…", C_HINT);
        client.fetchMe(client.token(), new BossSiteClient.Result<BossSiteClient.Me>()
        {
            @Override
            public void ok(BossSiteClient.Me value)
            {
                // 切区后旧请求的结果直接丢弃，避免把区服改回去
                if (my != gen || !shown || !reqZone.equals(client.zone())) return;
                me = value;
                paintZones();
                updateFooter();
                renderMe(value);
                if ("正在刷新…".contentEquals(status.getText())) status("");
                loadAvailability(my);
                loadActiveOrders(my);
            }

            @Override
            public void fail(String message, int code, String errorCode)
            {
                if (my != gen || !shown) return;
                if (code == 401)
                {
                    client.clearSession();
                    me = null;
                    updateLoginState();
                    status("SESSION_REPLACED".equals(errorCode)
                        ? "账号已在其他设备登录登录器，当前已下线" : "登录已过期，请重新登录", C_ERR);
                }
                else
                {
                    status("刷新失败：" + friendly(errorCode, message), C_ERR);
                }
            }
        });
    }

    /** 平台不可下单、第三方可下单且价格有效时走代售。 */
    private static boolean isConsignment(BossSiteClient.Me m)
    {
        return m != null && !m.availability.canOrder
            && m.consignment.canOrder && m.consignment.lowestPrice > 0;
    }

    private void renderMe(BossSiteClient.Me m)
    {
        accountLabel.setText("已登录 QQ " + m.qq
            + (m.serverName.isEmpty() ? "" : " · " + m.serverName)
            + (m.zoneActivated ? "" : " · 该区未开通，首次下单自动开通"));

        balanceCard.setVisibility(View.VISIBLE);
        supplyCard.setVisibility(View.VISIBLE);
        actionRow.setVisibility(View.VISIBLE);
        footer.setVisibility(View.VISIBLE);

        final boolean consignmentMode = isConsignment(m);

        // 售罄走代售时，大数字显示真正可用于代售的付费积分
        balanceLabel.setText(consignmentMode ? "付费积分" : "可用积分");
        balanceValue.setText(String.valueOf(
            consignmentMode ? m.points.paidAvailable : m.points.available));
        balanceSub.setText(consignmentMode
            ? "赠金 " + m.points.giftRemaining + "（不可用于第三方）"
            : "付费积分 " + m.points.paidAvailable + " · 赠金 " + m.points.giftRemaining);

        supplyDot.setBackground(dot(m.availability.canOrder ? "success" : "danger"));
        supplyTitle.setText("平台状态（" + currentSlot() + "）");
        String plat;
        if (m.availability.canOrder)
        {
            plat = "平台：可立即接单";
        }
        else
        {
            plat = m.availability.statusText.isEmpty()
                ? "平台：今日库存已售罄" : "平台：" + m.availability.statusText;
        }
        supplyQty.setText(plat);
        supplyQty.setTextColor(m.availability.canOrder ? CARD_MUTED : C_ERR);

        consHint.setVisibility(consignmentMode ? View.VISIBLE : View.GONE);
        consHint.setText(consignmentMode && !m.consignment.statusText.isEmpty()
            ? "付费积分下单已开启 · " + m.consignment.statusText
            : "付费积分下单已开启");

        boolean concurrencyOk = m.concurrency.active < m.concurrency.max;
        boolean enoughPlatform = m.pricing.basePrice <= 0
            || m.points.available >= m.pricing.basePrice;
        boolean enoughCons = m.consignment.lowestPrice > 0
            && m.points.paidAvailable >= m.consignment.lowestPrice;

        String btnText;
        boolean ready;
        if (consignmentMode)
        {
            ready = enoughCons && concurrencyOk;
            btnText = enoughCons ? "付费积分下单" : "付费积分不足（去充值）";
        }
        else if (!m.availability.canOrder)
        {
            ready = false;
            btnText = "暂不可下单";
        }
        else
        {
            ready = enoughPlatform && concurrencyOk;
            btnText = enoughPlatform ? "下单" : "积分不足（去充值）";
        }
        // 金额不足时按钮仍可点：点击后弹「去充值 / 转积分」引导（与文档一致）
        orderBtn.setText(btnText);
        orderBtn.setEnabled(true);
        orderBtn.setAlpha(ready ? 1f : 0.6f);

        if (consignmentMode)
        {
            if (!enoughCons)
            {
                lackHint.setVisibility(View.VISIBLE);
                lackHint.setText("付费积分不足：代售需要 " + m.consignment.lowestPrice
                    + "，当前付费 " + m.points.paidAvailable + "（可点按钮充值/转积分）");
            }
            else if (!concurrencyOk)
            {
                lackHint.setVisibility(View.VISIBLE);
                lackHint.setText("同时进行中订单已达上限（" + m.concurrency.active
                    + "/" + m.concurrency.max + "），请等待完成");
            }
            else
            {
                lackHint.setVisibility(View.GONE);
            }
        }
        else if (!m.availability.canOrder)
        {
            lackHint.setVisibility(View.VISIBLE);
            lackHint.setText("平台当前不可下单，等待放量或库存恢复");
        }
        else if (!enoughPlatform)
        {
            lackHint.setVisibility(View.VISIBLE);
            lackHint.setText("积分不足：需要 " + m.pricing.basePrice
                + "，当前 " + m.points.available + "（可点充值）");
        }
        else if (!concurrencyOk)
        {
            lackHint.setVisibility(View.VISIBLE);
            lackHint.setText("同时进行中订单已达上限（" + m.concurrency.active
                + "/" + m.concurrency.max + "），请等待完成");
        }
        else
        {
            lackHint.setVisibility(View.GONE);
        }
    }

    private void loadAvailability(final int my)
    {
        final String reqZone = client.zone();
        client.fetchPublicAvailability(reqZone, new BossSiteClient.Result<BossSiteClient.Supply>()
        {
            @Override
            public void ok(BossSiteClient.Supply s)
            {
                if (my != gen || !shown || !reqZone.equals(client.zone())) return;
                applyAvailability(s);
            }

            @Override
            public void fail(String message, int status, String code) {}
        });
    }

    private void applyAvailability(BossSiteClient.Supply s)
    {
        if (s.showQuantity && s.total != null && s.remaining != null)
        {
            supplyTrack.setVisibility(View.VISIBLE);
            int p = Math.max(0, Math.min(100, s.percent));
            LinearLayout.LayoutParams fillLp = (LinearLayout.LayoutParams) supplyFill.getLayoutParams();
            fillLp.weight = p;
            supplyFill.setLayoutParams(fillLp);
            LinearLayout.LayoutParams gapLp = (LinearLayout.LayoutParams) supplyGap.getLayoutParams();
            gapLp.weight = 100 - p;
            supplyGap.setLayoutParams(gapLp);
            GradientDrawable fillBg = new GradientDrawable();
            fillBg.setColor(p > 30 ? C_OK : p >= 10 ? C_WARN : C_ERR);
            fillBg.setCornerRadius(dp(3));
            supplyFill.setBackground(fillBg);
            supplyRemain.setText(s.remaining + " / " + s.total);
            supplyRemain.setVisibility(View.VISIBLE);
        }
        else
        {
            supplyTrack.setVisibility(View.GONE);
            supplyRemain.setText(s.title);
            supplyRemain.setVisibility(s.title.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void loadActiveOrders(final int my)
    {
        client.listOrders(client.token(), 20, 0, new BossSiteClient.Result<BossSiteClient.OrderPage>()
        {
            @Override
            public void ok(BossSiteClient.OrderPage value)
            {
                if (my != gen || !shown) return;
                renderActive(value);
            }

            @Override
            public void fail(String message, int status, String code) {}
        });
    }

    private void renderActive(BossSiteClient.OrderPage page)
    {
        activeList.removeAllViews();
        int n = 0;
        for (BossSiteClient.Order o : page.items)
        {
            if (o.terminal) continue;
            n++;
            activeList.addView(activeCard(o));
        }
        activeBox.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
    }

    private LinearLayout activeCard(BossSiteClient.Order o)
    {
        LinearLayout card = card(getContext(), false);
        card.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(getContext());
        String dun = o.dungeonName == null || o.dungeonName.isEmpty() ? ""
            : o.dungeonName + (o.difficulty == null || o.difficulty.isEmpty() ? "" : "-" + o.difficulty);
        title.setText("订单 " + o.orderId + " · " + o.channel + "频 " + o.roomNo + "房"
            + (dun.isEmpty() ? "" : " · " + dun)
            + " · " + sourceText(o));
        title.setTextColor(CARD_TEXT);
        title.setTextSize(13);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (o.canCancel)
        {
            TextView cancel = new TextView(getContext());
            cancel.setText("取消订单");
            cancel.setTextColor(C_ERR);
            cancel.setTextSize(12);
            cancel.setPadding(dp(8), dp(2), 0, dp(2));
            cancel.setOnClickListener(v -> confirmCancel(o));
            top.addView(cancel);
        }
        card.addView(top);

        TextView stage = new TextView(getContext());
        stage.setText(o.stageText.isEmpty() ? o.status : o.stageText);
        // 可取消阶段（Boss 号已进房、等移交房主）用琥珀色加粗提醒
        stage.setTextColor(o.canCancel ? C_WARN : CARD_MUTED);
        stage.setTextSize(12);
        if (o.canCancel) stage.setTypeface(Typeface.DEFAULT_BOLD);
        stage.setPadding(0, dp(4), 0, 0);
        card.addView(stage);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        card.setLayoutParams(lp);
        return card;
    }

    /** 履约来源：平台 / 代售 N分。 */
    static String sourceText(BossSiteClient.Order o)
    {
        if (o != null && "consignment".equals(o.fulfillmentSource))
        {
            return o.consignmentPrice > 0 ? "代售 " + o.consignmentPrice + "分" : "代售";
        }
        return "平台";
    }

    /** 下单来源渠道：launcher/web/qq_bot/game_chat。 */
    static String entryText(String ch)
    {
        if (ch == null) return "";
        switch (ch)
        {
            case "launcher": return "登录器";
            case "web": return "网页";
            case "qq_bot": return "QQ群";
            case "game_chat": return "游戏内";
            default: return ch;
        }
    }

    private void confirmCancel(final BossSiteClient.Order o)
    {
        NiceDialog.create(getContext())
            .title("取消订单")
            .message("确认取消订单 " + o.orderId + "？预占积分会立即释放。")
            .positive("取消订单", () ->
            {
                client.cancelOrder(client.token(), o.orderId,
                    new BossSiteClient.Result<BossSiteClient.Order>()
                    {
                        @Override
                        public void ok(BossSiteClient.Order value)
                        {
                            toast("订单已取消");
                            refreshAll(false);
                        }

                        @Override
                        public void fail(String message, int status, String code)
                        {
                            toast("ORDER_NOT_CANCELLABLE".equals(code)
                                ? "Boss 号已拿到房主，不能再取消" : "取消失败：" + friendly(code, message));
                            refreshAll(false);
                        }
                    });
            })
            .negative("再等等", null)
            .create()
            .show();
    }

    private void openOrder()
    {
        if (me == null || busy) return;
        if (!isConsignment(me))
        {
            openOrderWithGate();
            return;
        }
        // 代售：点击后向服务端静默询价，弹窗里展示刚查到的最新每单价格；
        // 主界面不显示「正在查询代售价格…」，避免售罄后残留提示。
        busy = true;
        client.fetchMe(client.token(), new BossSiteClient.Result<BossSiteClient.Me>()
        {
            @Override
            public void ok(BossSiteClient.Me value)
            {
                busy = false;
                me = value;
                renderMe(value);
                openOrderWithGate();
            }

            @Override
            public void fail(String message, int status, String code)
            {
                busy = false;
                if (status == 401)
                {
                    handleAuthFail(code);
                    return;
                }
                status("获取最新价格失败：" + friendly(code, message), C_ERR);
            }
        });
    }

    /** 下单前门禁：平台单按 available>=base_price，代售单按 paid_available>=lowest_price。 */
    private void openOrderWithGate()
    {
        if (me == null) return;
        if (isConsignment(me))
        {
            if (me.consignment.lowestPrice <= 0)
            {
                status("代售暂不可下单，请刷新", C_ERR);
                return;
            }
            if (me.points.paidAvailable < me.consignment.lowestPrice)
            {
                offerTopUp("付费积分不足",
                    "代售单只能使用充值/寄售付费积分。\n当前付费积分 "
                        + me.points.paidAvailable + "，当前每单 "
                        + me.consignment.lowestPrice
                        + " 积分。\n可以去官网充值，或从其他区 0 手续费转入。");
                return;
            }
        }
        else
        {
            if (!me.availability.canOrder)
            {
                status(me.availability.statusText.isEmpty()
                    ? "当前平台不可下单" : me.availability.statusText, C_ERR);
                refreshAll(false);
                return;
            }
            if (me.pricing.basePrice > 0 && me.points.available < me.pricing.basePrice)
            {
                offerTopUp("可用积分不足",
                    "平台下单需要 " + me.pricing.basePrice + " 分（当前可用 "
                        + me.points.available
                        + "）。\n可以去官网充值，或从其他区 0 手续费转入。");
                return;
            }
            if (me.concurrency.active >= me.concurrency.max)
            {
                status("同时进行中订单已达上限，请等待完成", C_ERR);
                return;
            }
        }
        BossOrderDialog.show((MainActivity) getContext(), me, () -> refreshAll(false));
    }

    /** 积分不够时的引导框：去充值（App 内）/ 转积分（外链）。 */
    private void offerTopUp(String title, String message)
    {
        NiceDialog.create(getContext())
            .title(title)
            .message(message)
            .positive("去充值", () -> BossRechargeDialog.show(
                (MainActivity) getContext(), me == null ? "" : me.qq, () -> refreshAll(false)))
            .negative("转积分", () -> openLink(false))
            .create()
            .show();
    }

    /** 401：清本地并回到登录态。 */
    private void handleAuthFail(String errorCode)
    {
        client.clearSession();
        me = null;
        updateLoginState();
        status("SESSION_REPLACED".equals(errorCode)
            ? "账号已在其他设备登录登录器，当前已下线" : "登录已过期，请重新登录", C_ERR);
    }

    private void openLink(boolean recharge)
    {
        if (me == null) return;
        String url = recharge ? me.links.recharge : me.links.transfer;
        if (url == null || url.isEmpty())
        {
            toast(recharge ? "暂无充值链接" : "暂无转区链接");
            return;
        }
        try
        {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        }
        catch (Exception e)
        {
            toast("无法打开浏览器：" + e.getMessage());
        }
    }

    private void updateLoginState()
    {
        boolean on = client.hasToken();
        introBox.setVisibility(on ? View.GONE : (mode == MODE_NONE ? View.VISIBLE : View.GONE));
        authBox.setVisibility(on ? View.GONE : (mode == MODE_NONE ? View.GONE : View.VISIBLE));
        accountBox.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on)
        {
            mode = MODE_NONE;
        }
        else
        {
            me = null;
            balanceCard.setVisibility(View.GONE);
            supplyCard.setVisibility(View.GONE);
            actionRow.setVisibility(View.GONE);
            activeBox.setVisibility(View.GONE);
            footer.setVisibility(View.GONE);
        }
    }

    // ---------- 小工具 ----------

    private LinearLayout card(Context ctx, boolean attached)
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
        if (attached) addView(box);
        return box;
    }

    private TextView bigAction(Context ctx, String text, boolean primary)
    {
        TextView b = new TextView(ctx);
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
            bg.setColor(CARD_BTN);
            bg.setStroke(dp(1), CARD_BORDER);
            b.setTextColor(C_TEXT);
        }
        b.setBackground(bg);
        return b;
    }

    private LinearLayout.LayoutParams bigLp(int topMargin)
    {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.topMargin = topMargin;
        return lp;
    }

    private GradientDrawable dot(String tone)
    {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor("success".equals(tone) ? C_OK
            : "warning".equals(tone) ? C_WARN : C_ERR);
        return d;
    }

    private String currentSlot()
    {
        java.util.Calendar c = java.util.Calendar.getInstance(
            java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        int h = c.get(java.util.Calendar.HOUR_OF_DAY);
        if (h < 8) return "00:00~08:00";
        if (h < 18) return "08:00~18:00";
        return "18:00~24:00";
    }

    private String friendly(String errorCode, String message)
    {
        if (errorCode == null) errorCode = "";
        switch (errorCode)
        {
            case "INVALID_QQ": return "QQ 号格式不正确";
            case "INVALID_CODE": return "验证码错误或已过期";
            case "RATE_LIMITED": return message.isEmpty() ? "发送过于频繁" : message;
            case "INVALID_LAUNCHER_APP": return "登录器标识未授权";
            case "SERVICE_UNAVAILABLE": return "服务维护中，请稍后重试";
            case "UNAUTHORIZED": return "登录已失效，请重新登录";
            case "SESSION_REPLACED": return "账号已在其他设备登录登录器，当前已下线";
            default: return message == null || message.isEmpty() ? "请求失败，请稍后重试" : message;
        }
    }

    private void status(String text)
    {
        status(text, C_HINT);
    }

    private void status(String text, int color)
    {
        status.setText(text);
        status.setTextColor(color);
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void toast(String s)
    {
        Toast.makeText(getContext(), s, Toast.LENGTH_SHORT).show();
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
