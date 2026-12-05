package com.betterddt.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 历史订单（Open API v1）：每页 20 条，上一页/下一页，显示总条数与区间。
 */
public class BossHistoryDialog
{
    private static final int C_TEXT = 0xFFE6EDF7;
    private static final int C_HINT = 0xFF8FA3BF;
    private static final int C_ERR = 0xFFFF6B6B;
    private static final int C_OK = 0xFF66BB6A;
    private static final int C_WARN = 0xFFE6A23C;
    private static final int C_ACCENT = 0xFF2A6FD6;
    private static final int C_CARD_BG = 0xFF1A2029;
    private static final int C_BORDER = 0xFF2A3441;

    private static final int PAGE = 20;

    private final Activity activity;
    private final BossSiteClient client;

    private LinearLayout listRows;
    private TextView pageInfo;
    private TextView prev;
    private TextView next;
    private int offset;
    private int total;

    private BossHistoryDialog(Activity activity)
    {
        this.activity = activity;
        this.client = new BossSiteClient(activity);
    }

    public static void show(Activity activity)
    {
        BossHistoryDialog holder = new BossHistoryDialog(activity);
        LinearLayout box = holder.build();
        Dialog d = NiceDialog.create(activity)
            .title("历史订单 · " + BossSiteClient.zoneLabel(holder.client.zone()))
            .closable(true)
            .maxHeight(0.9f)
            .content(box)
            .create();
        d.show();
        holder.load(0);
    }

    private LinearLayout build()
    {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(4), dp(2), dp(4), dp(2));

        listRows = new LinearLayout(activity);
        listRows.setOrientation(LinearLayout.VERTICAL);
        box.addView(listRows, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout pager = new LinearLayout(activity);
        pager.setOrientation(LinearLayout.HORIZONTAL);
        pager.setGravity(Gravity.CENTER_VERTICAL);
        pager.setPadding(0, dp(10), 0, 0);
        prev = pagerBtn("上一页");
        prev.setOnClickListener(v ->
        {
            if (offset >= PAGE) load(offset - PAGE);
        });
        pageInfo = new TextView(activity);
        pageInfo.setTextColor(C_HINT);
        pageInfo.setTextSize(12);
        pageInfo.setGravity(Gravity.CENTER);
        pageInfo.setText("—");
        next = pagerBtn("下一页");
        next.setOnClickListener(v ->
        {
            if (offset + PAGE < total) load(offset + PAGE);
        });
        pager.addView(prev, new LinearLayout.LayoutParams(dp(72), dp(34)));
        pager.addView(pageInfo, new LinearLayout.LayoutParams(0, dp(34), 1f));
        pager.addView(next, new LinearLayout.LayoutParams(dp(72), dp(34)));
        box.addView(pager);
        return box;
    }

    private TextView pagerBtn(String text)
    {
        TextView t = new TextView(activity);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(C_TEXT);
        t.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF232B36);
        bg.setCornerRadius(dp(6));
        t.setBackground(bg);
        return t;
    }

    private void load(final int newOffset)
    {
        listRows.removeAllViews();
        listRows.addView(tip("加载中…", C_HINT));
        client.listOrders(client.token(), PAGE, newOffset,
            new BossSiteClient.Result<BossSiteClient.OrderPage>()
            {
                @Override
                public void ok(BossSiteClient.OrderPage value)
                {
                    offset = newOffset;
                    total = value.total;
                    listRows.removeAllViews();
                    if (value.items.isEmpty())
                    {
                        listRows.addView(tip(newOffset == 0 ? "暂无订单" : "本页没有更多数据", C_HINT));
                    }
                    else
                    {
                        for (BossSiteClient.Order o : value.items) listRows.addView(row(o));
                    }
                    int from = total == 0 ? 0 : offset + 1;
                    int to = Math.min(offset + value.items.size(), total);
                    pageInfo.setText("共 " + total + " 条 · " + from + "-" + to);
                    prev.setAlpha(offset > 0 ? 1f : 0.4f);
                    next.setAlpha(offset + PAGE < total ? 1f : 0.4f);
                }

                @Override
                public void fail(String message, int status, String code)
                {
                    listRows.removeAllViews();
                    listRows.addView(tip("加载失败：" + (message == null ? "" : message), C_ERR));
                }
            });
    }

    private LinearLayout row(BossSiteClient.Order o)
    {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD_BG);
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), C_BORDER);
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        card.setLayoutParams(lp);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        String dun = o.dungeonName == null || o.dungeonName.isEmpty() ? ""
            : o.dungeonName + (o.difficulty == null || o.difficulty.isEmpty() ? "" : "-" + o.difficulty);
        title.setText((o.channel > 0 ? o.channel + "频 " : "")
            + (o.roomNo > 0 ? o.roomNo + "房" : "订单 " + o.orderId)
            + (dun.isEmpty() ? "" : " · " + dun));
        title.setTextColor(C_TEXT);
        title.setTextSize(13);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tag = new TextView(activity);
        tag.setText(statusText(o));
        tag.setTextColor(statusColor(o));
        tag.setTextSize(12);
        top.addView(tag);
        card.addView(top);

        TextView meta = new TextView(activity);
        String cost = "succeeded".equals(o.status)
            ? "实扣 " + o.settledPoints
            : (o.heldPoints > 0 ? "预占 " + o.heldPoints : "");
        String entry = entryText(o.entryChannel);
        meta.setText("订单 " + o.orderId + (cost.isEmpty() ? "" : " · " + cost)
            + " · " + sourceText(o)
            + (entry.isEmpty() ? "" : " · " + entry)
            + " · " + time(o.createdAt)
            + (o.failureMessage != null && !o.failureMessage.isEmpty()
                ? "\n失败原因：" + o.failureMessage : ""));
        meta.setTextColor(C_HINT);
        meta.setTextSize(11);
        meta.setPadding(0, dp(3), 0, 0);
        card.addView(meta);
        return card;
    }

    /** 履约来源：平台 / 代售 N分。 */
    private static String sourceText(BossSiteClient.Order o)
    {
        if ("consignment".equals(o.fulfillmentSource))
        {
            return o.consignmentPrice > 0 ? "代售 " + o.consignmentPrice + "分" : "代售";
        }
        return "平台";
    }

    /** 下单来源渠道：launcher/web/qq_bot/game_chat。 */
    private static String entryText(String ch)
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

    private String statusText(BossSiteClient.Order o)
    {
        if (o.terminal)
        {
            switch (o.status)
            {
                case "succeeded": return "已成功";
                case "cancelled": return "已取消";
                case "failed": return "失败";
                case "system_error": return "系统错误";
                case "manual_review": return "待确认";
                default: return o.status;
            }
        }
        if (!o.stageText.isEmpty()) return o.stageText;
        return o.status;
    }

    private int statusColor(BossSiteClient.Order o)
    {
        if ("succeeded".equals(o.status)) return C_OK;
        if ("failed".equals(o.status) || "system_error".equals(o.status)) return C_ERR;
        if ("cancelled".equals(o.status)) return C_HINT;
        return o.terminal ? C_TEXT : C_WARN;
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

    private int dp(int v)
    {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
