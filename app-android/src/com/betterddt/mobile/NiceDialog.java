package com.betterddt.mobile;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * 统一风格的模态框：与语音识别结果遮罩一致——
 * 半透明黑底 + 深色圆角卡片 + 灰色小标题 + 白色正文 + 底部绿色/灰色按钮。
 */
public class NiceDialog
{
    public interface OnItemClick
    {
        void onItem(int index);
    }

    public interface Action
    {
        void run();
    }

    private static final int C_CARD = 0xF21A2029;
    private static final int C_TITLE = 0xFFB8C6DA;
    private static final int C_TEXT = Color.WHITE;
    private static final int C_HINT = 0xFF8FA3BF;
    private static final int C_POS = 0xFF2E7D32;
    private static final int C_NEG = 0xFF3A3F47;
    private static final int C_ROW = 0xFF232B36;

    private final Context ctx;
    private String title;
    private String message;
    private View header;
    private View footer;
    private View content;
    private TextView titleView;
    private float maxHeightFactor = 0.66f;
    private String[] items;
    private boolean singleChoice;
    private int checked = -1;
    private OnItemClick itemClick;
    private String positive;
    private String negative;
    private Action onPositive;
    private Action onNegative;
    private Action onDismiss;
    private boolean cancelable = true;
    private boolean closable;
    private float widthScale = 0.90f;
    private int maxWidthDp = 420;

    private NiceDialog(Context ctx)
    {
        this.ctx = ctx;
    }

    public static NiceDialog create(Context ctx)
    {
        return new NiceDialog(ctx);
    }

    public NiceDialog title(String t)
    {
        title = t;
        return this;
    }

    public NiceDialog message(String m)
    {
        message = m;
        return this;
    }

    public NiceDialog content(View v)
    {
        content = v;
        return this;
    }

    /** 固定在滚动区上方的内容（如设置页 tab 栏） */
    public NiceDialog header(View v)
    {
        header = v;
        return this;
    }

    /** 列表项：点击后自动关闭 */
    public NiceDialog items(String[] list, OnItemClick cb)
    {
        items = list;
        singleChoice = false;
        itemClick = cb;
        return this;
    }

    /** 单选列表：点击后自动关闭，选中项打勾 */
    public NiceDialog singleChoice(String[] list, int checkedIndex, OnItemClick cb)
    {
        items = list;
        singleChoice = true;
        checked = checkedIndex;
        itemClick = cb;
        return this;
    }

    /** 固定在滚动区下方的内容（如底部主按钮），不随内容滚动 */
    public NiceDialog footer(View v)
    {
        footer = v;
        return this;
    }

    /** 弹窗最大高度占屏幕比例，默认 0.66 */
    public NiceDialog maxHeight(float factor)
    {
        maxHeightFactor = factor;
        return this;
    }

    /** 创建后动态改标题（设置页/更新提示用不到，但业务弹窗要显示实时数值） */
    public NiceDialog titleText(String t)
    {
        title = t;
        if (titleView != null) titleView.setText(t);
        return this;
    }

    public NiceDialog positive(String text, Action action)
    {
        positive = text;
        onPositive = action;
        return this;
    }

    public NiceDialog negative(String text, Action action)
    {
        negative = text;
        onNegative = action;
        return this;
    }

    public NiceDialog cancelable(boolean on)
    {
        cancelable = on;
        return this;
    }

    /** 右上角显示 ✕ 关闭按钮（设置等大弹窗用） */
    public NiceDialog closable(boolean on)
    {
        closable = on;
        return this;
    }

    /** 弹窗宽度：屏宽比例 + 最大 dp（设置页等宽内容用） */
    public NiceDialog width(float scale, int maxDp)
    {
        widthScale = scale;
        maxWidthDp = maxDp;
        return this;
    }

    public NiceDialog onDismiss(Action action)
    {
        onDismiss = action;
        return this;
    }

    public Dialog show()
    {
        Dialog d = create();
        d.show();
        return d;
    }

    public Dialog create()
    {
        final Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(cancelable);

        FrameLayout root = new FrameLayout(ctx);
        root.setPadding(dp(14), dp(14), dp(14), dp(14));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(C_CARD, 20));
        card.setPadding(dp(16), dp(14), dp(16), dp(12));
        root.addView(card, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (title != null && !title.isEmpty())
        {
            TextView tv = new TextView(ctx);
            titleView = tv;
            tv.setText(title);
            tv.setTextColor(C_TITLE);
            tv.setTextSize(13);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, 0, 0, dp(8));
            if (closable)
            {
                FrameLayout titleRow = new FrameLayout(ctx);
                titleRow.addView(tv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView x = new TextView(ctx);
                x.setText("✕");
                x.setTextColor(C_TITLE);
                x.setTextSize(17);
                x.setGravity(Gravity.CENTER);
                x.setPadding(dp(12), 0, dp(4), dp(6));
                x.setOnClickListener(v -> dismissSafely(dialog));
                titleRow.addView(x, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END | Gravity.TOP));
                card.addView(titleRow);
            }
            else
            {
                card.addView(tv);
            }
        }

        if (header != null)
        {
            card.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        final ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(false);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        card.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (footer != null)
        {
            style(footer);
            card.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        if (message != null && !message.isEmpty())
        {
            TextView tv = new TextView(ctx);
            tv.setText(message);
            tv.setTextColor(C_TEXT);
            tv.setTextSize(15);
            tv.setLineSpacing(dp(2), 1f);
            tv.setPadding(dp(2), dp(4), dp(2), dp(4));
            body.addView(tv);
        }

        if (content != null)
        {
            style(content);
            body.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        if (items != null)
        {
            for (int i = 0; i < items.length; i++)
            {
                final int index = i;
                boolean on = singleChoice && index == checked;
                TextView row = new TextView(ctx);
                row.setText(singleChoice ? ((on ? "✓  " : "     ") + items[i]) : items[i]);
                row.setTextColor(on ? 0xFF66BB6A : C_TEXT);
                row.setTextSize(15);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(12), dp(10), dp(12));
                row.setBackground(ripple(C_ROW));
                row.setOnClickListener(v ->
                {
                    dismissSafely(dialog);
                    if (itemClick != null) itemClick.onItem(index);
                });
                body.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                if (i < items.length - 1)
                {
                    View line = new View(ctx);
                    line.setBackgroundColor(0x1AFFFFFF);
                    body.addView(line, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
                }
            }
        }

        boolean hasButtons = positive != null || negative != null;
        if (hasButtons)
        {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(10), 0, 0);
            card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (negative != null)
            {
                Button b = actionButton(negative, C_NEG);
                b.setOnClickListener(v ->
                {
                    dismissSafely(dialog);
                    if (onNegative != null) onNegative.run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
                lp.setMargins(dp(3), 0, dp(3), 0);
                row.addView(b, lp);
            }
            if (positive != null)
            {
                Button b = actionButton(positive, C_POS);
                b.setOnClickListener(v ->
                {
                    dismissSafely(dialog);
                    if (onPositive != null) onPositive.run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
                lp.setMargins(dp(3), 0, dp(3), 0);
                row.addView(b, lp);
            }
        }

        dialog.setContentView(root);

        Window w = dialog.getWindow();
        if (w != null)
        {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.6f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            int width = Math.min((int) (dm.widthPixels * widthScale), dp(maxWidthDp));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        if (onDismiss != null)
        {
            dialog.setOnDismissListener(d ->
            {
                if (onDismiss != null) onDismiss.run();
            });
        }

        // 内容过高时限制滚动区高度，保证按钮始终可见
        scroll.post(() ->
        {
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            int max = (int) (dm.heightPixels * maxHeightFactor);
            int avail;
            if (footer == null)
            {
                // 无固定 footer：保持旧行为（滚动区直接按比例封顶），设置弹窗高度不变
                avail = max;
            }
            else
            {
                int other = card.getHeight() - scroll.getHeight();
                avail = Math.max(dp(80), max - Math.max(0, other));
            }
            if (scroll.getHeight() > avail)
            {
                ViewGroup.LayoutParams lp = scroll.getLayoutParams();
                lp.height = avail;
                scroll.setLayoutParams(lp);
            }
        });
        return dialog;
    }

    private void dismissSafely(Dialog d)
    {
        try { d.dismiss(); } catch (Exception ignored) {}
    }

    private Button actionButton(String text, int color)
    {
        Button b = new Button(ctx);
        b.setStateListAnimator(null);
        b.setElevation(0);
        b.setText(text);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        GradientDrawable bg = round(color, 10);
        b.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x55FFFFFF), bg, null));
        return b;
    }

    /** 表单内容适配深色卡片：输入框/开关/次级按钮 */
    private void style(View v)
    {
        if (v instanceof EditText)
        {
            EditText e = (EditText) v;
            e.setTextColor(Color.WHITE);
            e.setHintTextColor(C_HINT);
            try
            {
                e.setBackgroundTintList(ColorStateList.valueOf(0xFF4CAF50));
            }
            catch (Exception ignored) {}
        }
        else if (v instanceof Switch)
        {
            ((Switch) v).setTextColor(0xFFE6EEF8);
            try
            {
                ((Switch) v).setThumbTintList(ColorStateList.valueOf(0xFF66BB6A));
            }
            catch (Exception ignored) {}
        }
        else if (v instanceof Button)
        {
            Button b = (Button) v;
            b.setTextColor(Color.WHITE);
            b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x44FFFFFF), round(0xFF2A3340, 10), null));
            try
            {
                // 去掉主题自带的按钮底色 tint，否则会把深色圆角覆盖成浅灰
                b.setBackgroundTintList(null);
            }
            catch (Exception ignored) {}
        }
        else if (v instanceof TextView)
        {
            TextView t = (TextView) v;
            if (t.getCurrentTextColor() == Color.BLACK)
                t.setTextColor(0xFFE6EEF8);
        }
        if (v instanceof ViewGroup)
        {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) style(g.getChildAt(i));
        }
    }

    private GradientDrawable round(int color, int radiusDp)
    {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private RippleDrawable ripple(int color)
    {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(10));
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null);
    }

    private int dp(float v)
    {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }
}
