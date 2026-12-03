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

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Boss 战下单 / 订单列表：
 *  顶部 tab：下单 | 订单列表
 *  下单页：标题带（积分 · 余量），显示预计消耗，频道/房间号/密码（本进程内持久化）
 *  提交后：表单盖黑色遮罩 +「订单执行中…」+ 底部按钮变「取消订单」，轮询订单状态
 *  列表页：最近订单，进行中的可直接取消
 *  「确认下单」固定在 footer。
 */
public class BossOrderDialog
{
    private static final int C_TEXT = 0xFFE6EDF7;
    private static final int C_HINT = 0xFF8FA3BF;
    private static final int C_ERR = 0xFFFF6B6B;
    private static final int C_OK = 0xFF66BB6A;
    private static final int C_WARN = 0xFFE6A23C;
    private static final int C_ACCENT = 0xFF2A6FD6;
    private static final int C_TAB_OFF = 0xFF1A2029;

    // 本次 app 进程内持久化（重启进程后恢复默认）
    private static int sChannel = 1;
    private static String sRoom = "";
    private static String sPassword = "";
    private static boolean sHasPassword;
    private static String sActiveId = "";
    private static String sActiveNo = "";

    private final Activity activity;
    private final BossSiteClient client;
    private final BossSiteClient.Supply supply;
    private final Runnable onOrdered;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private NiceDialog builder;
    private Dialog dialog;

    private LinearLayout tabOrder;
    private LinearLayout tabList;
    private FrameLayout orderPage;
    private LinearLayout listPage;
    private LinearLayout listRows;
    private FrameLayout orderWrap;
    private View overlay;

    private TextView costValue;
    private Spinner channelSpinner;
    private EditText roomInput;
    private CheckBox passwordCheck;
    private EditText passwordInput;
    private TextView submitBtn;
    private TextView status;

    private long unitPrice = -1;
    private long balance = -1;
    private boolean busy;
    private boolean active;
    private String requestId = "";
    private String requestFingerprint = "";
    private String activeId = "";
    private String activeNo = "";
    private boolean polling;
    private int pollGen;
    private int page; // 0=下单 1=列表

    private BossOrderDialog(Activity activity, BossSiteClient.Supply supply, Runnable onOrdered)
    {
        this.activity = activity;
        this.supply = supply;
        this.onOrdered = onOrdered;
        this.client = new BossSiteClient(activity);
    }

    public static void show(Activity activity, BossSiteClient.Supply supply, Runnable onOrdered)
    {
        final BossOrderDialog holder = new BossOrderDialog(activity, supply, onOrdered);
        holder.builder = NiceDialog.create(activity)
            .title("Boss 战下单")
            .closable(true)
            .maxHeight(0.98f)
            .header(holder.buildTabs())
            .content(holder.buildContent())
            .footer(holder.buildFooter());
        holder.dialog = holder.builder.create();
        holder.dialog.setOnDismissListener(d -> holder.onDismiss());
        holder.dialog.show();
        holder.updateTitle();
        holder.loadBalance();
        holder.loadPrice();
        holder.visiblePage(0);
        if (!sActiveId.isEmpty())
        {
            holder.activeId = sActiveId;
            holder.activeNo = sActiveNo;
            holder.active = true;
            holder.applyActiveUi();
            holder.startPolling();
        }
    }

    // ---------- 顶部 tab ----------

    private LinearLayout buildTabs()
    {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(2), 0, dp(6));

        tabOrder = tab("下单");
        tabList = tab("订单列表");
        bar.addView(tabOrder, new LinearLayout.LayoutParams(0, dp(34), 1f));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(34), 1f);
        lp2.leftMargin = dp(6);
        bar.addView(tabList, lp2);

        tabOrder.setOnClickListener(v -> visiblePage(0));
        tabList.setOnClickListener(v -> visiblePage(1));
        return bar;
    }

    private LinearLayout tab(String text)
    {
        LinearLayout wrap = new LinearLayout(activity);
        wrap.setGravity(Gravity.CENTER);
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        wrap.addView(tv);
        wrap.setTag(tv);
        return wrap;
    }

    private void paintTabs()
    {
        for (int i = 0; i < 2; i++)
        {
            LinearLayout b = i == 0 ? tabOrder : tabList;
            TextView tv = (TextView) b.getTag();
            boolean on = page == i;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(8));
            bg.setColor(on ? C_ACCENT : C_TAB_OFF);
            b.setBackground(bg);
            tv.setTextColor(on ? Color.WHITE : 0xFFB8C6DA);
        }
    }

    private void visiblePage(int index)
    {
        page = index;
        orderPage.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        listPage.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        if (submitBtn != null) submitBtn.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        paintTabs();
        if (index == 1) loadOrders();
        updateTitle();
    }

    // ---------- 页面 ----------

    private FrameLayout buildContent()
    {
        FrameLayout root = new FrameLayout(activity);
        orderPage = new FrameLayout(activity);
        listPage = new LinearLayout(activity);
        listPage.setOrientation(LinearLayout.VERTICAL);
        listPage.setVisibility(View.GONE);
        root.addView(orderPage, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(listPage, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        buildOrderPage();
        buildListPage();
        return root;
    }

    private void buildOrderPage()
    {
        orderWrap = new FrameLayout(activity);
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(4), dp(2), dp(4), dp(2));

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

        // 频道
        LinearLayout channelRow = new LinearLayout(activity);
        channelRow.setOrientation(LinearLayout.HORIZONTAL);
        channelRow.setGravity(Gravity.CENTER_VERTICAL);
        channelRow.addView(label("频道"));
        channelSpinner = new Spinner(activity);
        String[] channels = new String[8];
        for (int i = 0; i < 8; i++) channels[i] = (i + 1) + " 频道";
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity,
            android.R.layout.simple_spinner_item, channels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        channelSpinner.setAdapter(adapter);
        channelSpinner.setSelection(Math.max(0, Math.min(7, sChannel - 1)));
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

        // 房间号
        LinearLayout roomRow = new LinearLayout(activity);
        roomRow.setOrientation(LinearLayout.HORIZONTAL);
        roomRow.setGravity(Gravity.CENTER_VERTICAL);
        roomRow.addView(label("房间号"));
        roomInput = new EditText(activity);
        roomInput.setHint("请输入房间号");
        roomInput.setTextSize(14);
        roomInput.setSingleLine(true);
        roomInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        roomInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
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

        // 密码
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
        passwordInput.addTextChangedListener(new android.text.TextWatcher()
        {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable e)
            {
                sPassword = e.toString().trim();
            }
        });
        passwordInput.setVisibility(sHasPassword ? View.VISIBLE : View.GONE);
        form.addView(passwordInput);

        orderWrap.addView(form, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 执行中遮罩
        FrameLayout mask = new FrameLayout(activity);
        mask.setBackgroundColor(0xCC000000);
        TextView maskText = new TextView(activity);
        maskText.setText("订单执行中…");
        maskText.setTextColor(Color.WHITE);
        maskText.setTextSize(16);
        maskText.setTypeface(Typeface.DEFAULT_BOLD);
        FrameLayout.LayoutParams mtLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER);
        mask.addView(maskText, mtLp);
        mask.setClickable(true);
        mask.setVisibility(View.GONE);
        orderWrap.addView(mask, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = mask;

        orderPage.addView(orderWrap, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void buildListPage()
    {
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("最近订单");
        title.setTextColor(C_TEXT);
        title.setTextSize(14);
        head.addView(title, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        listPage.addView(head);

        listRows = new LinearLayout(activity);
        listRows.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rowsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowsLp.topMargin = dp(6);
        listPage.addView(listRows, rowsLp);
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
            if (active) cancelActive();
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

    // ---------- 标题 / 数据 ----------

    private void updateTitle()
    {
        if (builder == null) return;
        if (page == 1)
        {
            builder.titleText("Boss 订单列表");
            return;
        }
        String bal = balance >= 0 ? String.valueOf(balance) : "—";
        String qty = "—";
        if (supply != null && supply.showQuantity && supply.remaining != null && supply.total != null)
        {
            qty = supply.remaining + "/" + supply.total;
        }
        builder.titleText("Boss 战下单（积分 " + bal + " · 余量 " + qty + "）");
    }

    private void setCost(long price)
    {
        if (price <= 0)
        {
            costValue.setText("—");
            return;
        }
        String num = String.valueOf(price);
        SpannableStringBuilder sb = new SpannableStringBuilder(num + " 积分");
        sb.setSpan(new ForegroundColorSpan(C_ACCENT), 0, num.length(),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, num.length(),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        costValue.setText(sb);
    }

    private void loadBalance()
    {
        client.fetchPoints(client.token(), new BossSiteClient.Result<BossSiteClient.Balance>()
        {
            @Override
            public void ok(BossSiteClient.Balance value)
            {
                balance = value.available;
                updateTitle();
            }

            @Override
            public void fail(String message, int code)
            {
                balance = -1;
                updateTitle();
            }
        });
    }

    private void loadPrice()
    {
        client.fetchPricing(client.token(), new BossSiteClient.Result<JSONObject>()
        {
            @Override
            public void ok(JSONObject value)
            {
                long p = 0;
                JSONObject preview = value.optJSONObject("promotion_preview");
                if (preview != null) p = preview.optLong("estimated_price", 0);
                if (p <= 0) p = value.optLong("current_base_price", 0);
                unitPrice = p;
                setCost(p);
                updateTitle();
            }

            @Override
            public void fail(String message, int code)
            {
                unitPrice = -1;
                setCost(-1);
            }
        });
    }

    // ---------- 下单 ----------

    private void confirm()
    {
        if (busy || active) return;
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
        if (room <= 0 || room > 9999)
        {
            setStatus("请输入正确的房间号", C_ERR);
            return;
        }
        final String password = passwordCheck.isChecked()
            ? passwordInput.getText().toString().trim() : "";

        String cost = unitPrice > 0 ? ("预计消耗 " + unitPrice + " 积分。") : "";
        NiceDialog.create(activity)
            .title("确认下单")
            .message("将下单到 " + channel + " 频 " + room + " 房"
                + (password.isEmpty() ? "" : "（含密码）")
                + "。" + cost + "\n下单会真实扣除积分并派遣 Boss 号进房，确认继续？")
            .positive("确认下单", () -> submit(channel, room, password))
            .negative("取消", null)
            .create()
            .show();
    }

    private void submit(final int channel, final int room, final String password)
    {
        String fpr = channel + "|" + room + "|" + password;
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
        setStatus("正在提交订单…", C_HINT);
        client.createOrder(client.token(), channel, room, password, true, requestId,
            new BossSiteClient.Result<JSONObject>()
            {
                @Override
                public void ok(JSONObject value)
                {
                    busy = false;
                    submitBtn.setAlpha(1f);
                    String id = value.optString("id", "");
                    String no = value.optString("order_no", "");
                    if (id.isEmpty()) id = String.valueOf(value.optLong("id", 0));
                    if (no.isEmpty()) no = id;
                    activeId = id;
                    activeNo = no;
                    sActiveId = id;
                    sActiveNo = no;
                    active = true;
                    applyActiveUi();
                    setStatus("已下单，订单执行中", C_OK);
                    Toast.makeText(activity, "已下单，Boss 号正在进房", Toast.LENGTH_SHORT).show();
                    if (onOrdered != null) onOrdered.run();
                    startPolling();
                }

                @Override
                public void fail(String message, int code)
                {
                    busy = false;
                    submitBtn.setAlpha(1f);
                    setStatus("下单失败：" + (code == 401 ? "登录已失效，请重新登录" : message), C_ERR);
                }
            });
    }

    private void applyActiveUi()
    {
        overlay.setVisibility(View.VISIBLE);
        setFieldsEnabled(false);
        submitBtn.setText("取消订单");
        setStatus("订单 " + activeNo + " 执行中", C_WARN);
        if (page != 0) visiblePage(0);
    }

    private void clearActive()
    {
        active = false;
        activeId = "";
        activeNo = "";
        sActiveId = "";
        sActiveNo = "";
        overlay.setVisibility(View.GONE);
        setFieldsEnabled(true);
        submitBtn.setText("确认下单");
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

    private void cancelActive()
    {
        if (!active || busy) return;
        NiceDialog.create(activity)
            .title("取消订单")
            .message("确认取消订单 " + activeNo + "？取消后可以重新下单。")
            .positive("取消订单", this::doCancel)
            .negative("再等等", null)
            .create()
            .show();
    }

    private void doCancel()
    {
        busy = true;
        submitBtn.setAlpha(0.6f);
        setStatus("正在取消…", C_HINT);
        client.cancelOrder(client.token(), activeId, new BossSiteClient.Result<JSONObject>()
        {
            @Override
            public void ok(JSONObject value)
            {
                busy = false;
                submitBtn.setAlpha(1f);
                String st = value.optString("status", "");
                if ("cancelled".equals(st))
                {
                    clearActive();
                    setStatus("订单已取消", C_HINT);
                    Toast.makeText(activity, "订单已取消", Toast.LENGTH_SHORT).show();
                }
                else
                {
                    setStatus("取消结果待确认，正在查询…", C_HINT);
                    pollOnce();
                }
                loadOrders();
            }

            @Override
            public void fail(String message, int code)
            {
                busy = false;
                submitBtn.setAlpha(1f);
                setStatus("取消失败：" + message, C_ERR);
            }
        });
    }

    // ---------- 订单状态轮询 ----------

    private void startPolling()
    {
        polling = true;
        pollGen++;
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
        if (activeId.isEmpty() || !active) return;
        final int my = ++pollGen;
        client.getOrder(client.token(), activeId, new BossSiteClient.Result<JSONObject>()
        {
            @Override
            public void ok(JSONObject value)
            {
                if (my != pollGen) return;
                String st = value.optString("status", "");
                if (st.isEmpty())
                {
                    setStatus("订单状态暂未确认，正在重试…", C_HINT);
                    schedule();
                    return;
                }
                if (isActiveStatus(st))
                {
                    setStatus("订单 " + activeNo + " 执行中", C_WARN);
                    schedule();
                    return;
                }
                stopPolling();
                if ("succeeded".equals(st))
                {
                    clearActive();
                    setStatus("订单已完成", C_OK);
                    Toast.makeText(activity, "订单已完成", Toast.LENGTH_SHORT).show();
                    if (onOrdered != null) onOrdered.run();
                }
                else if ("cancelled".equals(st))
                {
                    clearActive();
                    setStatus("订单已取消", C_HINT);
                }
                else
                {
                    clearActive();
                    String reason = value.optString("failure_reason", "");
                    if (reason.isEmpty()) reason = value.optString("failure_code", "");
                    setStatus("订单状态：" + statusText(st) + (reason.isEmpty() ? "" : "（" + reason + "）"), C_ERR);
                }
                loadOrders();
            }

            @Override
            public void fail(String message, int code)
            {
                if (my != pollGen) return;
                schedule();
            }
        });
    }

    private void schedule()
    {
        if (!polling) return;
        ui.postDelayed(this::pollOnce, 3000);
    }

    private boolean isActiveStatus(String st)
    {
        return "pending".equals(st) || "claimed".equals(st) || "running".equals(st)
            || "creating".equals(st) || "manual_review".equals(st);
    }

    private void onDismiss()
    {
        stopPolling();
        // 记住输入，方便下次打开
        if (channelSpinner != null) sChannel = channelSpinner.getSelectedItemPosition() + 1;
        if (roomInput != null) sRoom = roomInput.getText().toString().trim();
        if (passwordInput != null) sPassword = passwordInput.getText().toString().trim();
    }

    // ---------- 订单列表 ----------

    private void loadOrders()
    {
        client.listOrders(client.token(), new BossSiteClient.Result<JSONArray>()
        {
            @Override
            public void ok(JSONArray value)
            {
                renderOrders(value);
            }

            @Override
            public void fail(String message, int code)
            {
                listRows.removeAllViews();
                listRows.addView(tip("加载订单失败：" + message, C_ERR));
            }
        });
    }

    private void renderOrders(JSONArray arr)
    {
        listRows.removeAllViews();
        if (arr == null || arr.length() == 0)
        {
            listRows.addView(tip("暂无订单", C_HINT));
            return;
        }
        int n = Math.min(arr.length(), 20);
        for (int i = 0; i < n; i++)
        {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            listRows.addView(orderRow(o));
        }
    }

    private LinearLayout orderRow(JSONObject o)
    {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1A2029);
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), 0xFF2A3441);
        card.setBackground(bg);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(6);
        card.setLayoutParams(cardLp);

        final String id = o.optString("id", String.valueOf(o.optLong("id", 0)));
        final String no = o.optString("order_no", id);
        final String st = o.optString("status", "");
        int channel = o.optInt("channel_no", 0);
        int room = o.optInt("room_no", 0);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText((channel > 0 ? channel + "频 " : "") + (room > 0 ? room + "房" : "订单 " + no));
        title.setTextColor(C_TEXT);
        title.setTextSize(14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tag = new TextView(activity);
        tag.setText(statusText(st));
        tag.setTextColor(statusColor(st));
        tag.setTextSize(12);
        top.addView(tag);
        card.addView(top);

        LinearLayout bottom = new LinearLayout(activity);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        TextView meta = new TextView(activity);
        String dungeon = dungeonName(o);
        meta.setText("订单 " + shortNo(no)
            + (dungeon.isEmpty() ? "" : " · " + dungeon)
            + " · " + time(o.optString("created_at", "")));
        meta.setTextColor(C_HINT);
        meta.setTextSize(11);
        bottom.addView(meta, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (isActiveStatus(st))
        {
            TextView cancel = new TextView(activity);
            cancel.setText("取消");
            cancel.setTextColor(C_ERR);
            cancel.setTextSize(12);
            cancel.setPadding(dp(10), dp(2), 0, dp(2));
            cancel.setOnClickListener(v -> cancelFromList(id, no));
            bottom.addView(cancel);
        }
        card.addView(bottom);
        return card;
    }

    private void cancelFromList(final String id, final String no)
    {
        NiceDialog.create(activity)
            .title("取消订单")
            .message("确认取消订单 " + shortNo(no) + "？")
            .positive("取消订单", () ->
            {
                client.cancelOrder(client.token(), id, new BossSiteClient.Result<JSONObject>()
                {
                    @Override
                    public void ok(JSONObject value)
                    {
                        Toast.makeText(activity, "取消请求已提交", Toast.LENGTH_SHORT).show();
                        if (id.equals(activeId))
                        {
                            pollOnce();
                        }
                        loadOrders();
                    }

                    @Override
                    public void fail(String message, int code)
                    {
                        Toast.makeText(activity, "取消失败：" + message, Toast.LENGTH_LONG).show();
                    }
                });
            })
            .negative("再等等", null)
            .create()
            .show();
    }

    /** 副本名：优先协议识别结果（protocol_dungeon），退回 dungeon_name；都没有就留空 */
    private String dungeonName(JSONObject o)
    {
        JSONObject pd = o.optJSONObject("protocol_dungeon");
        if (pd != null)
        {
            String n = pd.optString("dungeon_name", "");
            String d = pd.optString("difficulty", "");
            if (!n.isEmpty()) return d.isEmpty() ? n : n + "-" + d;
        }
        String n = o.optString("dungeon_name", "");
        String d = o.optString("difficulty", "");
        if (!n.isEmpty()) return d.isEmpty() ? n : n + "-" + d;
        return o.optString("success_dungeon_name", "");
    }

    private TextView tip(String text, int color)
    {
        TextView t = new TextView(activity);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(13);
        t.setPadding(0, dp(12), 0, dp(4));
        return t;
    }

    private String shortNo(String no)
    {
        if (no == null) return "-";
        String s = no.trim().toUpperCase();
        if (s.matches("^B[0-9]{8}[0-9A-Z]{8}$")) return "B" + s.substring(s.length() - 8);
        if (s.matches("^B[0-9A-Z]{8}$")) return s;
        return s.length() > 12 ? s.substring(0, 12) : s;
    }

    private String time(String iso)
    {
        if (iso == null || iso.isEmpty()) return "";
        String t = iso.replace('T', ' ');
        int dot = t.indexOf('.');
        if (dot > 0) t = t.substring(0, dot);
        int plus = t.indexOf('+');
        if (plus > 0) t = t.substring(0, plus);
        return t.length() > 16 ? t.substring(0, 16) : t;
    }

    private String statusText(String st)
    {
        switch (st)
        {
            case "pending": return "待执行";
            case "claimed": return "已领取";
            case "running": return "执行中";
            case "creating": return "处理中";
            case "succeeded": return "已成功";
            case "cancelled": return "已取消";
            case "failed": return "失败";
            case "manual_review": return "待确认";
            case "system_error": return "系统错误";
            default: return st.isEmpty() ? "未知" : st;
        }
    }

    private int statusColor(String st)
    {
        if ("succeeded".equals(st)) return C_OK;
        if ("failed".equals(st) || "system_error".equals(st)) return C_ERR;
        if ("cancelled".equals(st)) return C_HINT;
        if (isActiveStatus(st)) return C_WARN;
        return C_TEXT;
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
