package com.betterddt.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.util.Rational;
import android.util.TypedValue;
import android.view.PixelCopy;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * M1 客户端壳：
 *  - 工作台：账号列表（增删改、渠道/区服/备注、托管开关）
 *  - 多标签：一个账号一个 WebView+Ruffle，可同时多开；底部标签栏切换
 *  - 回合自动切标签 / 自动托管 P 键：沿用桌面版 document.title 检测原理
 */
public class MainActivity extends Activity implements GameTab.Host
{
    private static final String TAG = "BetterDDT";
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ProxyServer gateway;
    private AccountStore store;
    private ServerListFetcher serverList;

    private FrameLayout root;
    private LinearLayout launcher;
    private FrameLayout gameArea;
    private LinearLayout leftRail;
    private LinearLayout rightRail;
    private Button rightTurnButton;

    private final Map<String, GameTab> tabs = new LinkedHashMap<>();
    private android.webkit.WebView debugView;
    private String activeTabId = null;
    /** 标签集合变化（新建标签）后需要重建左栏；回合信号的重复激活不应触发重建 */
    private boolean railsDirty;

    // 语音聊天输入（录音 → 本地 SenseVoice 识别 → 填入游戏聊天框）
    private static final int REQ_RECORD_AUDIO = 1001;
    private VoiceRecorder voiceRecorder;
    private Button voiceButton;
    private boolean voicePendingStart;
    private String voiceTabId;

    // 语音转文字测试（语音设置里按住说话）
    private VoiceRecorder testRecorder;
    private boolean pendingVoiceTest;

    // 蓝牙拍照键：按住=空格蓄力，松开=发射；测试模态框里只显示蓄力/发射状态
    private boolean remoteKeyHeld;
    private boolean remoteTestActive;
    private TextView remoteTestStatus;
    private Dialog remoteTestDialog;

    // 战斗仪表盘（右侧栏在回合开始时切换）
    private boolean battleMode;
    private Runnable moveTask;
    private Button arrowLeft;
    private Button arrowRight;
    private LinearLayout leftAccountList;
    private LinearLayout leftBottomBar;
    private Button arrowUp;
    private Button arrowDown;
    private LinearLayout bottomLeft;
    private Button micButton;
    private android.graphics.drawable.Drawable micNormalBg;
    private Button keyboardButton;
    private FrameLayout voiceOverlay;
    private LinearLayout voiceOverlayCard;
    private TextView voiceOverlayTitle;
    private TextView voiceHint;
    private View[] voiceBars;
    private boolean micCancelArmed;
    private float micDownY;
    private final Runnable voiceUiTick = new Runnable()
    {
        @Override
        public void run()
        {
            VoiceRecorder r = micRecorder;
            if (voiceOverlay == null || r == null || !r.isRecording()) return;
            if (voiceTimer != null)
            {
                voiceDotTick++;
                int dots = 1 + (voiceDotTick / 4) % 3;
                voiceTimer.setText("讲话中" + "...".substring(0, dots));
            }
            if (voiceBars != null)
            {
                int v = Math.round(r.level() * 30f);
                int on = v <= 0 ? 0 : (v <= 10 ? 1 : (v <= 20 ? 2 : 3));
                for (int i = 0; i < voiceBars.length; i++)
                {
                    voiceBars[i].setBackgroundColor(i < on ? 0xFF4CAF50 : 0x553A4250);
                }
            }
            ui.postDelayed(this, 100);
        }
    };
    private TextView voiceTimer;
    private int voiceDotTick;
    private VoiceRecorder micRecorder;
    private String micTabId;
    private boolean pendingMicStart;

    private static final int C_TAB_ON = 0xFF2A6FD6;
    private static final int C_TAB_OFF = 0xFF1A2029;

    private static final int C_BG = 0xFF101318;
    private static final int C_PANEL = 0xFF1A2029;
    private static final int C_TEXT = 0xFFE6EDF7;

    @Override
    protected void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        store = new AccountStore(this);
        // 屏蔽游戏输入法已改为固定开启（设置项移除）：旧版本关掉过的用户也强制回到开启
        store.setBlockGameIme(true);
        serverList = new ServerListFetcher(this);
        store.seedIfEmpty(buildSeedAccount());
        store.resetAutoPassOnce();
        store.resetRemoteOnce();
        store.seedMovesOnce();

        try
        {
            gateway = new ProxyServer(this);
        }
        catch (Exception e)
        {
            toast("网关启动失败: " + e);
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(C_BG);
        setContentView(root);
        hideSystemBars();

        buildLauncher();
        registerSimReceiver();
        handleDebugIntent(getIntent());
        UpdateChecker.registerReceiver(this);
        ui.postDelayed(() -> UpdateChecker.checkOnLaunch(this), 1500);
        ui.postDelayed(this::maybeShowBatteryGuide, 800);
    }

    private android.content.BroadcastReceiver simReceiver;

    private void registerSimReceiver()
    {
        simReceiver = new android.content.BroadcastReceiver()
        {
            @Override
            public void onReceive(android.content.Context c, android.content.Intent it)
            {
                handleDebugIntent(it);
            }
        };
        android.content.IntentFilter f = new android.content.IntentFilter("com.betterddt.SIM");
        if (android.os.Build.VERSION.SDK_INT >= 33)
        {
            registerReceiver(simReceiver, f, android.content.Context.RECEIVER_EXPORTED);
        }
        else
        {
            registerReceiver(simReceiver, f);
        }
    }

    @Override
    protected void onNewIntent(android.content.Intent intent)
    {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDebugIntent(intent);
    }

    /** ADB 调试入口：am start -n com.betterddt.mobile/.MainActivity --es sim turn */
    private void handleDebugIntent(android.content.Intent it)
    {
        if (it == null) return;
        String sim = it.getStringExtra("sim");
        if (sim == null) return;
        ui.postDelayed(() ->
        {
            if ("turn".equals(sim))
            {
                GameTab t = null;
                for (Map.Entry<String, GameTab> en : tabs.entrySet())
                {
                    if (!en.getKey().equals(activeTabId)) { t = en.getValue(); break; }
                }
                if (t == null && !tabs.isEmpty()) t = tabs.values().iterator().next();
                if (t != null)
                {
                    toast("模拟：" + t.account.user + " 轮到你出手");
                    onTabTurn(t, true);
                }
            }
            else if ("remoteon".equals(sim))
            {
                store.setRemoteEnabled(true);
                toast("蓝牙遥控器已启用（调试）");
            }
            else if ("remoteoff".equals(sim))
            {
                store.setRemoteEnabled(false);
                toast("蓝牙遥控器已停用（调试）");
            }
            else if ("srv7road".equals(sim))
            {
                final long t0 = System.currentTimeMillis();
                serverList.getAsync("7road经典", true, (list, error, real) ->
                    ui.post(() -> log("ui", "7road 列表：" + (list == null ? 0 : list.size())
                        + " 条 real=" + real + " " + (System.currentTimeMillis() - t0) + "ms"
                        + (error == null ? "" : " " + error))));
            }
            else if ("srv4399".equals(sim))
            {
                serverList.getAsync("4399", true, (list, error, real) ->
                    ui.post(() -> toast("4399 列表：" + (list == null ? 0 : list.size())
                        + " 条 real=" + real + (error == null ? "" : " " + error))));
            }
            else if ("fireenter".equals(sim))
            {
                store.setRemoteKey("Enter");
                store.setRemoteMode("key");
                triggerFire("broadcast-enter");
            }
            else if ("firespace".equals(sim))
            {
                store.setRemoteKey("Space");
                store.setRemoteMode("key");
                triggerFire("broadcast-space");
            }
            else if ("firep".equals(sim))
            {
                store.setRemoteKey("P");
                store.setRemoteMode("key");
                triggerFire("broadcast-p");
            }
            else if ("keytest".equals(sim))
            {
                if (gameArea == null) buildGameViews();
                if (debugView == null)
                {
                    debugView = new android.webkit.WebView(this);
                    debugView.getSettings().setJavaScriptEnabled(true);
                    debugView.setBackgroundColor(Color.BLACK);
                    gameArea.addView(debugView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
                debugView.bringToFront();
                debugView.setVisibility(View.VISIBLE);
                debugView.loadUrl("http://127.0.0.1:" + gatewayPort() + "/keytest.html");
                toast("已打开按键测试页");
            }
            else if ("firetest".equals(sim))
            {
                if (debugView != null)
                {
                    String js = "(function(){try{var p=document.querySelector('ruffle-player');"
                        + "if(!p)return 'no-player';"
                        + "if(!p.hasAttribute('tabindex'))p.setAttribute('tabindex','0');"
                        + "try{p.focus();}catch(e){}"
                        + "try{p.dispatchEvent(new FocusEvent('focusin',{bubbles:true}));}catch(e){}"
                        + "['keydown','keypress','keyup'].forEach(function(n){"
                        + "window.dispatchEvent(new KeyboardEvent(n,{key:' ',code:'Space',keyCode:32,which:32,bubbles:true,cancelable:true}));});"
                        + "return 'ok';}catch(e){return 'err '+e}})()";
                    debugView.evaluateJavascript(js, v -> toast("firetest -> " + v));
                }
            }
            else if ("closekeytest".equals(sim))
            {
                if (debugView != null)
                {
                    gameArea.removeView(debugView);
                    debugView.destroy();
                    debugView = null;
                }
            }
            else if ("pick".equals(sim))
            {
                GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
                if (t != null)
                {
                    toast("请点游戏画面（校准）");
                    t.pickPoint();
                }
            }
            else if ("tapmode".equals(sim))
            {
                store.setRemoteMode("tap");
                toast("开炮方式：点击坐标");
            }
            else if ("keymode".equals(sim))
            {
                store.setRemoteMode("key");
                toast("开炮方式：按键");
            }
            else if ("fire".equals(sim))
            {
                triggerFire("broadcast");
            }
            else if ("togglepass".equals(sim))
            {
                for (AccountStore.Account a : store.list())
                {
                    a.autoPass = !a.autoPass;
                    store.upsert(a);
                }
                for (GameTab t : tabs.values()) t.autoPass = !t.autoPass;
                toast("已切换托管开关");
            }
            else if ("voicefill".equals(sim))
            {
                // 验证文字注入链路：--es sim voicefill --es text "你好"
                GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
                String text = it.getStringExtra("text");
                if (t != null && text != null && !text.isEmpty())
                {
                    t.injectText(text);
                    toast("voicefill -> " + text);
                }
                else
                {
                    toast("先进入游戏并指定 --es text");
                }
            }
            else if ("asrtest".equals(sim))
            {
                // 本地离线识别自测：assets/sensevoice/zh.wav（无需麦克风）
                new Thread(() ->
                {
                    try
                    {
                        long t0 = System.currentTimeMillis();
                        byte[] wav = readAsset("sensevoice/zh.wav");
                        LocalAsr.init(MainActivity.this);
                        String text = LocalAsr.recognizeWav(wav);
                        log("asr", "selftest " + (System.currentTimeMillis() - t0) + "ms -> " + text);
                        toast("自测：" + text);
                    }
                    catch (Exception e)
                    {
                        log("asr", "selftest fail " + e);
                        toast("自测失败：" + e);
                    }
                }, "asr-selftest").start();
            }
            else if ("digtest".equals(sim))
            {
                GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
                if (t != null) dispatchDig(t); else log("turn", "digtest: no tab");
            }
            else if ("mictext".equals(sim))
            {
                GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
                String text = it.getStringExtra("text");
                if (t != null && text != null && !text.isEmpty()) sendVoiceText(t, text);
            }
            else if ("renderinfo".equals(sim))
            {
                GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
                if (t != null) t.logRenderInfo(); else toast("先进入游戏");
            }
            else if ("bgtick".equals(sim))
            {
                GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
                if (t != null)
                {
                    t.debugBackgroundTick(2000);
                    toast("后台 tick 测试 2s");
                }
                else
                {
                    toast("先进入游戏");
                }
            }
            else if ("battle".equals(sim))
            {
                // 调试：直接切到战斗仪表盘
                if (gameArea == null) buildGameViews();
                if (activeTabId == null && !tabs.isEmpty())
                {
                    activateTab(tabs.keySet().iterator().next(), false);
                }
                buildBattleRail();
                toast("战斗仪表盘（调试）");
            }
            else if ("normal".equals(sim))
            {
                showNormalRail();
                toast("普通工具栏（调试）");
            }
            else if ("movetest".equals(sim))
            {
                // 调试：保存一条出招并立即播放（验证持久化 + 50ms 数字键）
                if (gameArea == null) buildGameViews();
                if (activeTabId == null && !tabs.isEmpty())
                {
                    activateTab(tabs.keySet().iterator().next(), false);
                }
                store.saveMove(null, "12");
                buildBattleRail();
                playMove("12");
                toast("movetest：出招 12");
            }
            else if ("switchturn".equals(sim))
            {
                // 调试：把所有账号的回合行为改成「切换到本标签」
                for (AccountStore.Account a : store.list())
                {
                    a.turnAction = "switch";
                    a.autoPass = false;
                    store.upsert(a);
                }
                for (GameTab t : tabs.values())
                {
                    t.turnAction = "switch";
                    t.autoPass = false;
                }
                refreshRails();
                toast("回合行为已改为：切换到本标签");
            }
            else if ("battery".equals(sim))
            {
                // 调试：重新展示省电策略引导
                store.setBatteryGuideShown(false);
                maybeShowBatteryGuide(true);
            }
            else if ("batteryreset".equals(sim))
            {
                // 调试：清掉已展示标记，下次冷启动会再次提示
                store.setBatteryGuideShown(false);
                toast("省电引导标记已重置");
            }
            else if ("pip".equals(sim))
            {
                // 调试：直接进入悬浮小窗
                tryEnterPip();
            }
        }, 800);
    }

    /** 隐藏状态栏/导航栏（沉浸式）；部分 ROM 需在 setContentView 之后调用 */
    private void hideSystemBars()
    {
        try
        {
            if (android.os.Build.VERSION.SDK_INT >= 30)
            {
                getWindow().setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController wic =
                    (root != null) ? root.getWindowInsetsController() : null;
                if (wic == null) wic = getWindow().getDecorView().getWindowInsetsController();
                if (wic != null)
                {
                    wic.hide(android.view.WindowInsets.Type.systemBars());
                    wic.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            }
            else
            {
                getWindow().getDecorView().setSystemUiVisibility(
                    android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                        | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        }
        catch (Exception ignored) {}
    }

    private AccountStore.Account buildSeedAccount()
    {
        AccountStore.Account a = new AccountStore.Account();
        a.platform = LocalAccounts.PLATFORM;
        a.user = LocalAccounts.USER;
        a.pass = LocalAccounts.PASS;
        a.serverId = LocalAccounts.SERVER_ID;
        a.note = "主号";
        return a;
    }

    // ------------------------------------------------------------ 工作台

    private void buildLauncher()
    {
        if (launcher != null && launcher.getParent() instanceof ViewGroup)
            ((ViewGroup) launcher.getParent()).removeView(launcher);
        launcher = new LinearLayout(this);
        launcher.setOrientation(LinearLayout.VERTICAL);
        launcher.setBackgroundColor(C_BG);
        launcher.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView title = new TextView(this);
        title.setText("弹弹堂登录器 · 账号列表");
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(20);
        launcher.addView(title);

        TextView hint = new TextView(this);
        hint.setText("点账号进入游戏（可多开）；长按编辑/删除。");
        hint.setTextColor(0xFF8FA3BF);
        hint.setTextSize(12);
        launcher.addView(hint);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setId(1001);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        launcher.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout ops = new LinearLayout(this);
        ops.setOrientation(LinearLayout.HORIZONTAL);
        ops.setGravity(Gravity.CENTER_VERTICAL);

        Button add = new Button(this);
        add.setText("＋ 添加账号");
        add.setOnClickListener(v -> showEditDialog(null));
        ops.addView(add);

        Button settings = new Button(this);
        settings.setText("设置");
        settings.setOnClickListener(v -> showSettings());
        ops.addView(settings);

        launcher.addView(ops);

        // 有游戏视图时保留 WebView 挂载，账号列表只作为覆盖层（避免反复 detach 导致画面冻结）
        if (tabs.isEmpty() || gameArea == null)
        {
            root.removeAllViews();
            gameArea = null;
            leftRail = null;
            rightRail = null;
            arrowLeft = null;
            arrowRight = null;
            leftAccountList = null;
            leftBottomBar = null;
            arrowUp = null;
            arrowDown = null;
            micButton = null;
            micNormalBg = null;
            keyboardButton = null;
            battleLayer = null;
            battleViews.clear();
            editorLayer = null;
            uiEditing = false;
        }
        root.addView(launcher, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        refreshLauncher();
    }

    private void refreshLauncher()
    {
        LinearLayout list = launcher.findViewById(1001);
        if (list == null) return;
        list.removeAllViews();

        List<AccountStore.Account> accounts = store.list();
        if (accounts.isEmpty())
        {
            TextView empty = new TextView(this);
            empty.setText("还没有账号，点「添加账号」开始。");
            empty.setTextColor(0xFF8FA3BF);
            list.addView(empty);
            return;
        }
        for (AccountStore.Account a : accounts)
        {
            // 旧账号只有数字 ID：用缓存把显示名补上
            if (a.serverName == null || a.serverName.isEmpty())
            {
                String nm = serverList.cachedName(a.platform, a.serverId);
                if (!nm.isEmpty())
                {
                    a.serverName = nm;
                    store.upsert(a);
                }
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(C_PANEL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(6), 0, 0);
            row.setLayoutParams(lp);

            TextView label = new TextView(this);
            label.setText(a.display());
            label.setTextColor(C_TEXT);
            label.setTextSize(15);
            row.addView(label, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            // 已登录过的账号（有标签页）= 在线：按钮显示「进入游戏」，并多一个「下线」
            boolean online = tabs.containsKey(a.id);

            Button enter = new Button(this);
            enter.setText(online ? "进入游戏" : "登录游戏");
            if (online)
            {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xFF2A6FD6);
                bg.setCornerRadius(dp(8));
                enter.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x55FFFFFF), bg, null));
                enter.setTextColor(Color.WHITE);
            }
            enter.setOnClickListener(v -> openTab(a));
            row.addView(enter);

            // 在线账号在「进入游戏」后面再给一个红色「下线」按钮
            if (online)
            {
                Button offline = new Button(this);
                offline.setText("下线");
                GradientDrawable redBg = new GradientDrawable();
                redBg.setColor(0xFFE5484D);
                redBg.setCornerRadius(dp(8));
                offline.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x55FFFFFF), redBg, null));
                offline.setTextColor(Color.WHITE);
                offline.setOnClickListener(v ->
                {
                    closeTab(a.id);
                    refreshLauncher();
                });
                LinearLayout.LayoutParams offLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                offLp.setMargins(dp(8), 0, 0, 0);
                row.addView(offline, offLp);
            }

            row.setOnLongClickListener(v ->
            {
                showAccountMenu(a);
                return true;
            });
            list.addView(row);
        }
    }

    private void showAccountMenu(final AccountStore.Account a)
    {
        NiceDialog.create(this)
            .title(a.display())
            .items(new String[]{"编辑", "删除"}, which ->
            {
                if (which == 0)
                {
                    showEditDialog(a);
                }
                else
                {
                    NiceDialog.create(this)
                        .title("删除账号")
                        .message("确定删除账号 " + a.user + " ？")
                        .positive("删除", () ->
                        {
                            closeTab(a.id);
                            store.remove(a.id);
                            refreshLauncher();
                        })
                        .negative("取消", null)
                        .show();
                }
            })
            .negative("取消", null)
            .show();
    }

    private void showEditDialog(final AccountStore.Account existing)
    {
        final AccountStore.Account a = existing != null ? existing : new AccountStore.Account();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);

        EditText platform = field(box, "渠道（7road / 7road经典 / 4399 / 7k7k）", a.platform);
        EditText user = field(box, "账号", a.user);
        EditText pass = field(box, "密码", a.pass);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout serverRow = new LinearLayout(this);
        serverRow.setOrientation(LinearLayout.HORIZONTAL);
        serverRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText serverId = new EditText(this);
        serverId.setHint("区服（点击右侧「选择区服」）");
        serverId.setText((a.serverName == null || a.serverName.isEmpty()) ? a.serverId : a.serverName);
        final String[] chosenId = {a.serverId};
        final String[] chosenName = {a.serverName == null ? "" : a.serverName};
        serverId.setTextSize(14);
        serverRow.addView(serverId, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button pickServer = new Button(this);
        pickServer.setText("选择区服");
        serverRow.addView(pickServer);
        box.addView(serverRow);

        final EditText platformRef = platform;
        pickServer.setOnClickListener(v -> showServerPicker(
            platformRef.getText().toString().trim(), serverId, chosenId, chosenName));
        EditText note = field(box, "备注", a.note);

        NiceDialog.create(this)
            .title(existing == null ? "添加账号" : "编辑账号")
            .content(box)
            .positive("保存", () ->
            {
                a.platform = platform.getText().toString().trim();
                a.user = user.getText().toString().trim();
                a.pass = pass.getText().toString();
                String typed = serverId.getText().toString().trim();
                if (typed.equals(chosenName[0]) || typed.equals(chosenId[0]))
                {
                    // 仍是选择结果：保存 id + 名字
                    a.serverId = chosenId[0];
                    a.serverName = chosenName[0];
                }
                else
                {
                    // 用户手填：当作 serverId
                    a.serverId = typed;
                    a.serverName = "";
                }
                a.note = note.getText().toString().trim();
                if (a.user.isEmpty() || a.pass.isEmpty())
                {
                    toast("账号/密码不能为空");
                    return;
                }
                store.upsert(a);
                refreshLauncher();
            })
            .negative("取消", null)
            .show();
    }

    /** 按渠道拉取真实服务器列表并让用户选择（桌面版 ServerList.cs 的 Android 移植） */
    private void showServerPicker(String platform, EditText target,
                                  String[] chosenId, String[] chosenName)
    {
        final String pf = (platform == null || platform.isEmpty()) ? "7road经典" : platform;
        final android.app.Dialog progress = NiceDialog.create(this)
            .title("获取服务器列表")
            .message("渠道：" + pf + "，7road 需逐区探测，通常 10~60 秒…")
            .negative("取消", null)
            .show();

        serverList.getAsync(pf, false, (list, error, real) ->
            ui.post(() ->
            {
                if (isFinishing()) return;
                try { progress.dismiss(); } catch (Exception ignored) {}
                if (list == null || list.isEmpty())
                {
                    toast("没有可用服务器，请手填区服 ID");
                    return;
                }
                final String[] titles = new String[list.size()];
                for (int i = 0; i < list.size(); i++) titles[i] = list.get(i).title;
                NiceDialog.create(this)
                    .title("选择区服（" + pf + (real ? "" : " · 兜底列表") + "）")
                    .items(titles, which ->
                    {
                        ServerListFetcher.Server sv = list.get(which);
                        String show = (sv.name == null || sv.name.isEmpty())
                            ? (sv.num + "区") : sv.title;
                        chosenId[0] = sv.id;
                        chosenName[0] = show;
                        target.setText(show);
                        toast("已选择 " + show);
                    })
                    .negative("取消", null)
                    .show();
                if (error != null) toast(error);
            }));
    }

    private EditText field(LinearLayout parent, String hint, String value)
    {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value == null ? "" : value);
        et.setTextSize(14);
        parent.addView(et);
        return et;
    }

    private void showSettings()
    {
        final LinearLayout battle = buildBattleSettings();
        final LinearLayout appSettings = buildAppSettings();
        final LinearLayout voiceSettings = buildVoiceSettings();
        bossPanel = new BossSettingsPanel(this);
        final LinearLayout about = buildAboutSettings();

        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(0, dp(2), 0, dp(4));

        final Button tabBattle = tabButton("战斗设置");
        final Button tabApp = tabButton("应用设置");
        final Button tabVoice = tabButton("语音设置");
        final Button tabBoss = tabButton("Boss下单");
        final Button tabAbout = tabButton("关于");
        final Button[] tabs = {tabBattle, tabApp, tabVoice, tabBoss, tabAbout};
        for (Button b : tabs) tabBar.addView(b);

        final FrameLayout frames = new FrameLayout(this);
        frames.addView(battle);
        frames.addView(appSettings);
        frames.addView(voiceSettings);
        frames.addView(bossPanel);
        frames.addView(about);
        appSettings.setVisibility(View.GONE);
        voiceSettings.setVisibility(View.GONE);
        bossPanel.setVisibility(View.GONE);
        about.setVisibility(View.GONE);

        final Runnable paint = () ->
        {
            for (int i = 0; i < tabs.length; i++)
            {
                boolean on = frames.getChildAt(i).getVisibility() == View.VISIBLE;
                tabs[i].setBackgroundColor(on ? C_TAB_ON : C_TAB_OFF);
                tabs[i].setTextColor(on ? Color.WHITE : 0xFFB8C6DA);
            }
        };
        for (int i = 0; i < tabs.length; i++)
        {
            final int index = i;
            tabs[i].setOnClickListener(v ->
            {
                for (int j = 0; j < frames.getChildCount(); j++)
                {
                    frames.getChildAt(j).setVisibility(j == index ? View.VISIBLE : View.GONE);
                }
                paint.run();
                if (index == 3) bossPanel.onShown();
                else bossPanel.onHidden();
            });
        }
        paint.run();

        Dialog d = NiceDialog.create(this)
            .title("设置")
            .closable(true)
            .width(0.96f, 760)
            .header(tabBar)
            .content(frames)
            .create();
        settingsDialog = d;
        d.setOnDismissListener(x ->
        {
            settingsDialog = null;
            if (bossPanel != null)
            {
                bossPanel.onHidden();
                bossPanel = null;
            }
            updateBossRailButton();
        });
        d.show();
    }

    /** 关于：版本与实现说明 */
    private LinearLayout buildAboutSettings()
    {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(4), dp(4), dp(4), dp(8));

        TextView name = new TextView(this);
        name.setText("弹弹堂登录器");
        name.setTextColor(C_TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextSize(20);
        box.addView(name);

        TextView ver = new TextView(this);
        ver.setText("版本 " + appVersion());
        ver.setTextColor(0xFF8FA3BF);
        ver.setTextSize(12);
        box.addView(ver);

        TextView desc = new TextView(this);
        desc.setText("弹弹堂 Android 登录器：多渠道账号管理、多标签多开、回合自动切换与托管，"
            + "内置快捷出招、蓝牙拍照键和本地离线语音输入。");
        desc.setTextColor(0xFFE6EEF8);
        desc.setTextSize(14);
        desc.setLineSpacing(dp(2), 1f);
        desc.setPadding(0, dp(12), 0, dp(6));
        box.addView(desc);

        TextView tech = new TextView(this);
        tech.setText("渲染：WebView + 自编译 Ruffle 0.8.0（本地补丁版）\n"
            + "语音：SenseVoice 本地离线识别，音频不上传\n"
            + "平台：7road / 7road经典 / 4399 / 7k7k");
        tech.setTextColor(0xFFB8C6DA);
        tech.setTextSize(12);
        tech.setLineSpacing(dp(3), 1f);
        box.addView(tech);

        TextView legal = new TextView(this);
        legal.setText("仅供个人学习与操作辅助，请遵守游戏服务条款。");
        legal.setTextColor(0xFF8FA3BF);
        legal.setTextSize(11);
        legal.setPadding(0, dp(14), 0, 0);
        box.addView(legal);

        Button checkUpdate = new Button(this);
        checkUpdate.setText("检测更新");
        checkUpdate.setOnClickListener(v -> UpdateChecker.checkManually(this));
        box.addView(checkUpdate);

        TextView repo = linkText("开源地址：github.com/NekoCasterMHB/better-ddt-android",
            "https://github.com/NekoCasterMHB/better-ddt-android");
        box.addView(repo);

        // 同系列电脑版（Windows）
        TextView pcTitle = new TextView(this);
        pcTitle.setText("电脑版（Windows）");
        pcTitle.setTextColor(C_TEXT);
        pcTitle.setTypeface(Typeface.DEFAULT_BOLD);
        pcTitle.setTextSize(15);
        pcTitle.setPadding(0, dp(16), 0, dp(2));
        box.addView(pcTitle);

        TextView pcDesc = new TextView(this);
        pcDesc.setText("Better DDT Desktop：C# + CefSharp 客户端，多开免手切、老板键、"
            + "屏距计算 / 力度帮打 / 备忘录。");
        pcDesc.setTextColor(0xFFB8C6DA);
        pcDesc.setTextSize(12);
        pcDesc.setLineSpacing(dp(2), 1f);
        box.addView(pcDesc);

        box.addView(linkText("电脑版下载：ddt-update.orange-trees.com/latest",
            "https://ddt-update.orange-trees.com/latest"));
        box.addView(linkText("GitHub Releases（便携包 / 历史版本）",
            "https://github.com/NekoCasterMHB/better-ddt-desktop/releases"));
        box.addView(linkText("电脑版项目主页：github.com/NekoCasterMHB/better-ddt-desktop",
            "https://github.com/NekoCasterMHB/better-ddt-desktop"));

        return box;
    }

    /** 关于页里的可点击链接（蓝色小字） */
    private TextView linkText(String label, final String url)
    {
        TextView v = new TextView(this);
        v.setText(label);
        v.setTextColor(0xFF7FB2FF);
        v.setTextSize(12);
        v.setPadding(0, dp(8), 0, 0);
        v.setOnClickListener(x ->
        {
            try
            {
                startActivity(new android.content.Intent(
                    android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
            }
            catch (Exception ignored) {}
        });
        return v;
    }

    private String appVersion()
    {
        try
        {
            String v = getPackageManager()
                .getPackageInfo(getPackageName(), 0).versionName;
            if (v != null && !v.isEmpty()) return v;
        }
        catch (Exception ignored) {}
        return "1.0";
    }

    private Button tabButton(String text)
    {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setPadding(dp(2), dp(8), dp(2), dp(8));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** 战斗设置：蓝牙拍照键（按住=空格蓄力，松开=发射） */
    private LinearLayout buildBattleSettings()
    {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);

        // ---- 战斗 UI 自定义（置顶）----
        TextView uiTitle = new TextView(this);
        uiTitle.setText("战斗 UI");
        uiTitle.setTextColor(C_TEXT);
        uiTitle.setTypeface(Typeface.DEFAULT_BOLD);
        uiTitle.setTextSize(15);
        uiTitle.setPadding(0, dp(8), 0, 0);
        box.addView(uiTitle);

        TextView uiHint = new TextView(this);
        uiHint.setText("拖动调整现有按钮位置，或新增自定义按键按钮；自定义按钮仅在战斗仪表盘显示。");
        uiHint.setTextColor(0xFF8FA3BF);
        uiHint.setTextSize(12);
        box.addView(uiHint);

        Button customUi = new Button(this);
        customUi.setText("战斗UI自定义（拖动 / 新增按钮）");
        customUi.setOnClickListener(v -> showBattleUiEditorPage());
        box.addView(customUi);

        // ---- 快捷出招 ----
        TextView movesTitle = new TextView(this);
        movesTitle.setText("快捷出招");
        movesTitle.setTextColor(C_TEXT);
        movesTitle.setTypeface(Typeface.DEFAULT_BOLD);
        movesTitle.setTextSize(15);
        movesTitle.setPadding(0, dp(16), 0, 0);
        box.addView(movesTitle);

        TextView movesHint = new TextView(this);
        movesHint.setText("勾选后，每次轮到本账号出手会自动展开战斗界面右侧的出招列表。");
        movesHint.setTextColor(0xFF8FA3BF);
        movesHint.setTextSize(12);
        box.addView(movesHint);

        Switch autoExpand = new Switch(this);
        autoExpand.setText("轮到出手自动展开出招列表");
        autoExpand.setChecked(store.autoExpandMoves());
        autoExpand.setOnCheckedChangeListener((b, on) ->
        {
            store.setAutoExpandMoves(on);
            toast(on ? "轮到出手时会自动展开出招列表" : "已关闭自动展开");
        });
        box.addView(autoExpand);

        // ---- 蓝牙拍照键 ----
        TextView title = new TextView(this);
        title.setText("蓝牙拍照键发射");
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(15);
        title.setPadding(0, dp(16), 0, 0);
        box.addView(title);

        TextView hint = new TextView(this);
        hint.setText("启用后，战斗中按住蓝牙拍照键 = 按住空格（蓄力），松开 = 发射。");
        hint.setTextColor(0xFF8FA3BF);
        hint.setTextSize(12);
        box.addView(hint);

        Switch enable = new Switch(this);
        enable.setText("启用蓝牙拍照键");
        enable.setChecked(store.remoteEnabled());
        box.addView(enable);

        final Button test = new Button(this);
        test.setText("测试蓝牙拍照发射");
        test.setVisibility(store.remoteEnabled() ? View.VISIBLE : View.GONE);
        test.setOnClickListener(v -> showRemoteTestDialog());
        box.addView(test);

        enable.setOnCheckedChangeListener((b, on) ->
        {
            store.setRemoteEnabled(on);
            test.setVisibility(on ? View.VISIBLE : View.GONE);
            if (!on) remoteKeyHeld = false;
            toast(on ? "蓝牙拍照键已启用（按住蓄力，松开发射）" : "蓝牙拍照键已关闭");
        });

        TextView info = new TextView(this);
        info.setText("最近按键码：" + store.lastRemoteKeyCode());
        info.setTextColor(0xFF8FA3BF);
        info.setTextSize(12);
        box.addView(info);

        return box;
    }

    /** 应用设置：后台保活 / 省电策略 */
    private LinearLayout buildAppSettings()
    {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(12));

        TextView title = new TextView(this);
        title.setText("后台保活");
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(15);
        title.setPadding(0, dp(8), 0, 0);
        box.addView(title);

        TextView hint = new TextView(this);
        hint.setText("切后台时自动缩成悬浮小窗，避免 WebView 被系统冻结导致断线。");
        hint.setTextColor(0xFF8FA3BF);
        hint.setTextSize(12);
        box.addView(hint);

        Switch pip = new Switch(this);
        pip.setText("切后台自动悬浮小窗");
        pip.setChecked(store.pipEnabled());
        pip.setOnCheckedChangeListener((b, on) ->
        {
            store.setPipEnabled(on);
            updatePipState();
            toast(on ? "已开启：按 Home 自动缩成悬浮小窗" : "已关闭悬浮小窗（切后台可能断线）");
        });
        box.addView(pip);

        Switch pipMute = new Switch(this);
        pipMute.setText("悬浮小窗时静音");
        pipMute.setChecked(store.pipMute());
        pipMute.setOnCheckedChangeListener((b, on) ->
        {
            store.setPipMute(on);
            if (pipActive && on)
            {
                for (GameTab t : tabs.values()) t.setVolume(0f);
            }
            toast(on ? "小窗时将静音" : "小窗时保持声音");
        });
        box.addView(pipMute);

        Button battery = new Button(this);
        battery.setText(isIgnoringBatteryOptimizations()
            ? "省电策略：无限制 ✓" : "省电策略：设为无限制（防断线）");
        battery.setOnClickListener(v -> openBatterySettings());
        box.addView(battery);

        return box;
    }

    /** 移除语音模型：两次确认 */
    private void confirmRemoveVoiceModel(Runnable paint)
    {
        NiceDialog.create(this)
            .title("移除语音模型")
            .message("移除后需要重新下载（或等首次识别时重新解压内置模型）才能继续语音识别。")
            .positive("继续", () ->
                NiceDialog.create(this)
                    .title("再次确认")
                    .message("确定移除语音模型？约 230MB 文件会被删除，此操作不可撤销。")
                    .positive("移除", () ->
                    {
                        removeVoiceModelFiles();
                        if (paint != null) paint.run();
                        toast("已移除语音模型");
                    })
                    .negative("取消", null)
                    .create()
                    .show())
            .negative("取消", null)
            .create()
            .show();
    }

    private void removeVoiceModelFiles()
    {
        try
        {
            java.io.File dir = new java.io.File(getFilesDir(), LocalAsr.ASSET_DIR);
            new java.io.File(dir, LocalAsr.MODEL).delete();
            new java.io.File(dir, LocalAsr.MODEL + ".part").delete();
            LocalAsr.reset();
        }
        catch (Exception e)
        {
            toast("移除失败：" + e);
        }
    }

    /** 语音设置：启用语音输入、屏蔽游戏输入法、按住说话测试 */
    private LinearLayout buildVoiceSettings()
    {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(12));

        TextView voiceTitle = new TextView(this);
        voiceTitle.setText("语音聊天输入（本地离线 SenseVoice）");
        voiceTitle.setTextColor(C_TEXT);
        voiceTitle.setTypeface(Typeface.DEFAULT_BOLD);
        voiceTitle.setTextSize(15);
        voiceTitle.setPadding(0, dp(10), 0, 0);
        box.addView(voiceTitle);

        TextView voiceHint = new TextView(this);
        voiceHint.setText("识别在本机离线完成，音频不会上传；开启后点游戏聊天框会按住说话填入。");
        voiceHint.setTextColor(0xFF8FA3BF);
        voiceHint.setTextSize(12);
        voiceHint.setLineSpacing(dp(2), 1f);
        voiceHint.setPadding(0, dp(2), 0, dp(4));
        box.addView(voiceHint);

        Switch voiceEnable = new Switch(this);
        voiceEnable.setText("启用语音输入");
        voiceEnable.setChecked(store.voiceEnabled());
        LinearLayout.LayoutParams enableLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        enableLp.topMargin = dp(4);
        box.addView(voiceEnable, enableLp);

        voiceEnable.setOnCheckedChangeListener((b, on) ->
        {
            // 与输入法互不影响：只控制语音输入本身
            store.setVoiceEnabled(on);
            if (micButton != null) micButton.setVisibility(on ? View.VISIBLE : View.GONE);
            toast(on ? "语音输入已启用" : "语音输入已关闭");
        });

        // ---- 语音模型下载（APK 不再内置 230MB 模型）----
        TextView modelTitle = new TextView(this);
        modelTitle.setText("语音模型（约 230MB）");
        modelTitle.setTextColor(C_TEXT);
        modelTitle.setTypeface(Typeface.DEFAULT_BOLD);
        modelTitle.setTextSize(15);
        modelTitle.setPadding(0, dp(16), 0, 0);
        box.addView(modelTitle);

        final TextView modelStatus = new TextView(this);
        modelStatus.setTextColor(0xFF8FA3BF);
        modelStatus.setTextSize(12);
        modelStatus.setLineSpacing(dp(1), 1f);
        final long[] dlProgress = {0, 0};
        // 用 TextView 做大按钮/小按钮，避免 NiceDialog 统一重设 Button 背景
        final TextView modelBtn = new TextView(this);
        modelBtn.setGravity(Gravity.CENTER);
        modelBtn.setClickable(true);
        final Runnable paintModel = () ->
        {
            if (ModelDownloader.isRunning())
            {
                long total = dlProgress[1] > 0 ? dlProgress[1] : LocalAsr.MODEL_BYTES;
                int pct = (int) Math.min(100, dlProgress[0] * 100 / Math.max(1, total));
                modelStatus.setText("下载中：" + pct + "%（" + (dlProgress[0] / 1048576)
                    + " / " + (total / 1048576) + " MB）");
                modelBtn.setText("取消下载");
            }
            else if (LocalAsr.hasExtractedModel(this))
            {
                modelStatus.setText("已就绪，可离线识别");
                modelBtn.setText("移除语音模型");
                modelBtn.setVisibility(View.VISIBLE);
            }
            else if (LocalAsr.hasModel(this))
            {
                modelStatus.setText("已内置（首次识别时自动解压）");
                modelBtn.setVisibility(View.GONE);
            }
            else
            {
                modelStatus.setText("未下载（约 230MB）：语音输入不可用");
                modelBtn.setText("下载模型");
                modelBtn.setVisibility(View.VISIBLE);
            }
        };
        modelBtn.setOnClickListener(v ->
        {
            if (ModelDownloader.isRunning())
            {
                ModelDownloader.cancel();
                ui.postDelayed(paintModel, 200);
                return;
            }
            if (LocalAsr.hasExtractedModel(this))
            {
                confirmRemoveVoiceModel(paintModel);
                return;
            }
            dlProgress[0] = 0;
            dlProgress[1] = 0;
            ModelDownloader.start(this, new ModelDownloader.Listener()
            {
                @Override
                public void onProgress(long done, long total)
                {
                    ui.post(() ->
                    {
                        dlProgress[0] = done;
                        dlProgress[1] = total;
                        paintModel.run();
                    });
                }

                @Override
                public void onDone()
                {
                    ui.post(() ->
                    {
                        paintModel.run();
                        toast("语音模型下载完成");
                    });
                }

                @Override
                public void onError(String message)
                {
                    ui.post(() ->
                    {
                        paintModel.run();
                        toast(message);
                    });
                }
            });
            paintModel.run();
        });
        modelBtn.setTextSize(11);
        modelBtn.setAllCaps(false);
        modelBtn.setTextColor(0xFFFF8A80);
        modelBtn.setMinWidth(0);
        modelBtn.setMinimumWidth(0);
        modelBtn.setMinHeight(0);
        modelBtn.setMinimumHeight(0);
        modelBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable modelBg = new GradientDrawable();
        modelBg.setColor(0x33FF5252);
        modelBg.setCornerRadius(dp(6));
        modelBtn.setBackground(modelBg);

        LinearLayout modelRow = new LinearLayout(this);
        modelRow.setOrientation(LinearLayout.HORIZONTAL);
        modelRow.setGravity(Gravity.CENTER_VERTICAL);
        modelRow.addView(modelStatus, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams modelBtnLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modelBtnLp.leftMargin = dp(8);
        modelRow.addView(modelBtn, modelBtnLp);
        LinearLayout.LayoutParams modelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modelLp.topMargin = dp(6);
        box.addView(modelRow, modelLp);
        paintModel.run();

        // ---- 语音转文字测试：按住说话，松开识别并弹窗显示 ----
        TextView testTitle = new TextView(this);
        testTitle.setText("识别测试");
        testTitle.setTextColor(C_TEXT);
        testTitle.setTypeface(Typeface.DEFAULT_BOLD);
        testTitle.setTextSize(15);
        LinearLayout.LayoutParams testTitleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        testTitleLp.topMargin = dp(16);
        box.addView(testTitle, testTitleLp);

        TextView testHint = new TextView(this);
        testHint.setText("按住下面的按钮说话，松开后显示识别结果（不会填入游戏）。");
        testHint.setTextColor(0xFF8FA3BF);
        testHint.setTextSize(12);
        testHint.setLineSpacing(dp(2), 1f);
        testHint.setPadding(0, dp(2), 0, 0);
        box.addView(testHint);

        final Button voiceTest = new Button(this);
        voiceTest.setText("语音转文字测试（按住说话）");
        voiceTest.setTextSize(14);
        voiceTest.setOnTouchListener((v, e) ->
        {
            switch (e.getActionMasked())
            {
                case android.view.MotionEvent.ACTION_DOWN:
                    startVoiceTest(voiceTest);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    stopVoiceTestAndShow(voiceTest);
                    return true;
                default:
                    return true;
            }
        });
        LinearLayout.LayoutParams testLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        testLp.topMargin = dp(8);
        box.addView(voiceTest, testLp);

        return box;
    }

    /** 测试模态框：按住拍照键显示「蓄力中」，松开显示「发射」 */
    private void showRemoteTestDialog()
    {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(12), dp(24), dp(12));

        remoteTestStatus = new TextView(this);
        remoteTestStatus.setText("按住蓝牙拍照键…");
        remoteTestStatus.setTextColor(C_TEXT);
        remoteTestStatus.setTextSize(22);
        remoteTestStatus.setGravity(Gravity.CENTER);
        remoteTestStatus.setPadding(0, dp(24), 0, dp(24));
        box.addView(remoteTestStatus);

        TextView hint = new TextView(this);
        hint.setText("按住拍照键 → 显示「蓄力中」；松开 → 显示「发射」。\n"
            + "战斗中蓝牙拍照键等于空格：按住蓄力、松开发射。");
        hint.setTextColor(0xFF8FA3BF);
        hint.setTextSize(12);
        box.addView(hint);

        remoteTestActive = true;
        remoteKeyHeld = false;
        Dialog dialog = NiceDialog.create(this)
            .title("测试蓝牙拍照发射")
            .content(box)
            .positive("关闭", null)
            .create();
        remoteTestDialog = dialog;
        // 对话框有自己的窗口，按键先到这里（Activity.dispatchKeyEvent 收不到）
        dialog.setOnKeyListener((d, keyCode, event) ->
        {
            if (!isRemoteKey(keyCode)) return false;
            int action = event.getAction();
            if (action == android.view.KeyEvent.ACTION_DOWN)
            {
                store.setLastRemoteKeyCode(keyCode);
                if (!remoteKeyHeld)
                {
                    remoteKeyHeld = true;
                    if (remoteTestStatus != null) remoteTestStatus.setText("蓄力中…");
                    log("fire", "test key=" + keyCode + " down(charge)");
                }
                return true;
            }
            if (action == android.view.KeyEvent.ACTION_UP)
            {
                remoteKeyHeld = false;
                if (remoteTestStatus != null) remoteTestStatus.setText("发射！");
                log("fire", "test key=" + keyCode + " up(fire)");
                return true;
            }
            return true;
        });
        dialog.setOnDismissListener(d ->
        {
            remoteTestActive = false;
            remoteTestStatus = null;
            remoteTestDialog = null;
            remoteKeyHeld = false;
        });
        dialog.show();
    }

    private boolean isRemoteKey(int code)
    {
        for (int k : REMOTE_KEYS)
        {
            if (k == code) return true;
        }
        return false;
    }

    private void applyFitMode(String mode)
    {
        for (GameTab t : tabs.values()) t.setFitMode(mode);
    }

    // ------------------------------------------------------------ 多标签

    private void buildGameViews()
    {
        stopBootWatch();
        bootOverlay = null;
        launcher = null;
        editorLayer = null;
        battleLayer = null;
        battleViews.clear();
        uiEditing = false;
        if (gameArea != null)
        {
            ViewGroup parent = (ViewGroup) gameArea.getParent();
            if (parent != null) parent.removeView((View) gameArea.getParent());
            gameArea.removeAllViews();
        }

        // 外层：横向 = 左卡片栏 | 游戏区 | 右工具栏（并列，避免被 WebView 覆盖）
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackgroundColor(Color.BLACK);

        leftRail = new LinearLayout(this);
        leftRail.setOrientation(LinearLayout.VERTICAL);
        leftRail.setBackgroundColor(0xFF0B0F14);
        leftRail.setPadding(dp(4), dp(6), dp(4), dp(6));

        // 左栏固定结构：工作台 + 可滚动账号列表（权重） + 底部固定区（▲▼ + 麦克风）
        Button leftWorkbench = railButton("账号列表");
        leftWorkbench.setOnClickListener(v -> showLauncher());
        leftRail.addView(leftWorkbench);

        ScrollView accScroll = new ScrollView(this);
        leftAccountList = new LinearLayout(this);
        leftAccountList.setOrientation(LinearLayout.VERTICAL);
        accScroll.addView(leftAccountList);
        leftRail.addView(accScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        leftBottomBar = new LinearLayout(this);
        leftBottomBar.setOrientation(LinearLayout.VERTICAL);
        arrowUp = arrowHoldButton("▲", "ArrowUp");
        arrowDown = arrowHoldButton("▼", "ArrowDown");
        arrowUp.setVisibility(View.GONE);
        arrowDown.setVisibility(View.GONE);
        leftBottomBar.addView(arrowUp);
        leftBottomBar.addView(arrowDown);

        micButton = createMicButton();
        micButton.setVisibility(store.voiceEnabled() ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        micLp.setMargins(0, dp(6), 0, dp(2));
        leftBottomBar.addView(micButton, micLp);

        // 语音按钮下方的键盘按钮（只有图标）：调起/收起系统输入法
        keyboardButton = createKeyboardButton();
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        kbLp.setMargins(0, dp(4), 0, dp(2));
        leftBottomBar.addView(keyboardButton, kbLp);

        leftRail.addView(leftBottomBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rightRail = new LinearLayout(this);
        rightRail.setOrientation(LinearLayout.VERTICAL);
        rightRail.setBackgroundColor(0xFF0B0F14);
        rightRail.setPadding(dp(4), dp(6), dp(4), dp(6));
        rightRail.setGravity(Gravity.CENTER_HORIZONTAL);
        buildRightRail();

        final FrameLayout area = new FrameLayout(this);
        area.setBackgroundColor(Color.BLACK);

        row.addView(leftRail, new LinearLayout.LayoutParams(dp(80), ViewGroup.LayoutParams.MATCH_PARENT));
        row.addView(area, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        row.addView(rightRail, new LinearLayout.LayoutParams(dp(80), ViewGroup.LayoutParams.MATCH_PARENT));

        root.removeAllViews();
        root.addView(row, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        gameArea = area;

        // 已存在的标签重新挂到中间游戏区
        for (GameTab t : tabs.values())
        {
            if (t.webView.getParent() != null)
            {
                ((ViewGroup) t.webView.getParent()).removeView(t.webView);
            }
            area.addView(t.webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            t.webView.setVisibility(View.GONE);
        }

        // 左右方向键：左下 / 右下各一个（仅战斗仪表盘显示，底部避开聊天条）
        arrowLeft = sideArrowButton("◀", "ArrowLeft");
        arrowRight = sideArrowButton("▶", "ArrowRight");
        arrowLeft.setElevation(dp(60));
        arrowRight.setElevation(dp(60));
        arrowLeft.setVisibility(View.GONE);
        arrowRight.setVisibility(View.GONE);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(dp(68), dp(84));
        llp.gravity = Gravity.START | Gravity.BOTTOM;
        llp.leftMargin = dp(24);
        llp.bottomMargin = dp(22);
        area.addView(arrowLeft, llp);
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(dp(68), dp(84));
        rlp.gravity = Gravity.END | Gravity.BOTTOM;
        rlp.rightMargin = dp(24);
        rlp.bottomMargin = dp(22);
        area.addView(arrowRight, rlp);

        // 侧栏宽度 = 中间区按 5:3 完整显示后可利用的黑边（左右各一半）
        row.addOnLayoutChangeListener((v, l, t2, r, b, ol, ot, orr, ob) ->
        {
            int w = r - l;
            int h = b - t2;
            if (w <= 0 || h <= 0) return;
            float gameW = h * 1000f / 600f;
            int side = (int) Math.max(dp(56), (w - gameW) / 2f);
            LinearLayout.LayoutParams lpL = (LinearLayout.LayoutParams) leftRail.getLayoutParams();
            lpL.width = side;
            leftRail.setLayoutParams(lpL);
            LinearLayout.LayoutParams lpR = (LinearLayout.LayoutParams) rightRail.getLayoutParams();
            lpR.width = side;
            rightRail.setLayoutParams(lpR);
        });

        refreshRails();
        applyPipChrome();
    }

    /** 右侧工具栏（当前为占位：托管/设置/两个预留按钮） */
    private void buildRightRail()
    {
        if (rightRail == null) return;
        battleMode = false;
        GameTab active = activeTabId == null ? null : tabs.get(activeTabId);
        if (active != null) active.setBattleMode(false);
        setArrowsVisible(false);
        updateLeftArrows();
        rightRail.removeAllViews();
        final Button turn = railButton("回合·切");
        rightTurnButton = turn;
        styleTurnButton(turn, currentTurnAction());
        turn.setOnClickListener(v ->
        {
            GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
            if (t == null) { toast("先进入游戏"); return; }
            final String[] opts = {"切换到本标签", "发送 P（过回合）", "1+2 自埋（左/右轮流）"};
            int cur = "pass".equals(t.turnAction) ? 1 : ("dig".equals(t.turnAction) ? 2 : 0);
            NiceDialog.create(this)
                .title("轮到该账号时")
                .singleChoice(opts, cur, which ->
                {
                    String action = which == 1 ? "pass" : (which == 2 ? "dig" : "switch");
                    t.turnAction = action;
                    t.autoPass = "pass".equals(action);
                    store.setTurnAction(t.account.id, action);
                    styleTurnButton(rightTurnButton, action);
                    refreshRails();
                    toast("已设置：" + opts[which]);
                })
                .negative("取消", null)
                .show();
        });
        rightRail.addView(turn);

        // 第七大道怀旧服 + Boss 站已登录：回合按钮下方给一个红色下单入口
        // 右栏在 activeTabId 赋值前就会构建，所以按钮常驻、按条件切可见性
        Button boss = railButton("购买boss");
        android.graphics.drawable.GradientDrawable bossBg =
            new android.graphics.drawable.GradientDrawable();
        bossBg.setColor(0xFFD23B3B);
        bossBg.setCornerRadius(dp(8));
        boss.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x66FFFFFF), bossBg, null));
        boss.setTextColor(Color.WHITE);
        boss.setOnClickListener(v -> openBossOrderFromRail());
        rightBossButton = boss;
        rightRail.addView(boss);

        Button keys = railButton("战斗UI");
        GradientDrawable keysBg = new GradientDrawable();
        keysBg.setColor(0xFFF0812C);
        keysBg.setCornerRadius(dp(8));
        keys.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x66FFFFFF), keysBg, null));
        keys.setTextColor(Color.WHITE);
        keys.setOnClickListener(v -> buildBattleRail());
        rightRail.addView(keys);

        // 退出战斗仪表盘：收起悬浮按钮层
        if (battleLayer != null)
        {
            battleLayer.removeAllViews();
            battleLayer.setVisibility(View.GONE);
        }
        battleViews.clear();
        applyPipChrome();
    }

    /** 第七大道怀旧服（Boss 站只支持这个渠道） */
    private boolean isBossChannel(String platform)
    {
        if (platform == null) return false;
        String p = platform.trim();
        return p.contains("怀旧") || "7road经典".equals(p);
    }

    /** 当前标签是否满足「第七大道怀旧服 + Boss 站已登录」 */
    private boolean bossRailVisible()
    {
        GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
        return t != null
            && isBossChannel(t.account.platform)
            && new BossSiteClient(this).hasToken();
    }

    private void updateBossRailButton()
    {
        if (rightBossButton == null) return;
        rightBossButton.setVisibility(bossRailVisible() ? View.VISIBLE : View.GONE);
    }

    /** 右侧栏「购买boss」：先取一次放量，再弹下单框 */
    private void openBossOrderFromRail()
    {
        final BossSiteClient client = new BossSiteClient(this);
        if (!client.hasToken())
        {
            toast("请先在 设置 → Boss下单 登录");
            return;
        }
        client.fetchMe(client.token(), new BossSiteClient.Result<BossSiteClient.Me>()
        {
            @Override
            public void ok(BossSiteClient.Me value)
            {
                BossOrderDialog.show(MainActivity.this, value, () -> refreshRails());
            }

            @Override
            public void fail(String message, int status, String code)
            {
                if (status == 401 || "SESSION_REPLACED".equals(code))
                {
                    client.clearSession();
                    toast("SESSION_REPLACED".equals(code)
                        ? "账号已在其他设备登录登录器，当前已下线"
                        : "登录已过期，请重新登录");
                    updateBossRailButton();
                    return;
                }
                toast("读取账户失败：" + message);
            }
        });
    }

    private Button railButton(String text)
    {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setPadding(dp(4), dp(10), dp(4), dp(10));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, 0);
        b.setLayoutParams(lp);
        addRipple(b);
        return b;
    }

    // ------------------------------------------------------------ 战斗仪表盘

    private static final int MOVE_LIST_ID = 2001;
    private boolean movesOpen;

    // ===== 战斗悬浮层：9 个内置按钮 + 自定义按钮（可拖动，位置持久化） =====

    private FrameLayout battleLayer;
    private FrameLayout editorLayer;
    private final Map<String, View> battleViews = new HashMap<>();
    private final Map<String, float[]> battlePos = new HashMap<>();
    private final List<CustomBtn> battleCustom = new ArrayList<>();
    private Map<String, float[]> editorPos;
    private List<CustomBtn> editorCustom;
    private boolean uiEditing;
    private boolean editorStandalone;
    private boolean editorHadGame;
    private boolean editorWasBattle;
    private Dialog settingsDialog;
    private BossSettingsPanel bossPanel;
    private Button rightBossButton;

    private View bootOverlay;
    private Runnable bootPoll;
    private String bootTabId;

    private static final String[] BUILTIN_IDS =
        {"back", "quick", "plane", "ultimate", "fire", "up", "down", "left", "right"};

    private static class CustomBtn
    {
        String id = "c" + UUID.randomUUID().toString().substring(0, 8);
        String label = "";
        String key = "";
        float x = 0.5f;
        float y = 0.5f;
    }

    private float[] defaultPos(String id)
    {
        int W = Math.max(1, uiW());
        int H = Math.max(1, uiH());

        // 右侧工具栏中心 / 左侧工具栏中心（取真实布局，自带挖孔/黑边偏移）
        int rcx = W - dp(40);
        if (rightRail != null && rightRail.getWidth() > 0)
            rcx = rightRail.getLeft() + rightRail.getWidth() / 2;
        int lcx = dp(40);
        if (leftRail != null && leftRail.getWidth() > 0)
            lcx = leftRail.getLeft() + leftRail.getWidth() / 2;

        // 原版右栏：返回(40高) / 快捷出招(40高) 顶部排列
        int backY = dp(32);
        int quickY = dp(78);
        // 原版底部：开火 84、必杀 84、飞机 84，含 6dp 内边距与 4/8dp 间距
        int fireY = H - dp(56);
        int ultY = H - dp(152);
        int planeY = H - dp(244);
        // 原版左栏底部：麦克风 52dp + 上下键 64dp
        int downY = H - dp(98);
        int upY = H - dp(166);
        // 原版两侧方向键：左右各 24dp 边距、底部 22dp
        int sideY = H - dp(64);

        int leftX = dp(80) + dp(24) + dp(34);
        int rightX = W - dp(80) - dp(24) - dp(34);
        if (gameArea != null && gameArea.getWidth() > 0)
        {
            leftX = gameArea.getLeft() + dp(24) + dp(34);
            rightX = gameArea.getRight() - dp(24) - dp(34);
        }

        switch (id)
        {
            case "back":     return new float[]{rcx / (float) W, backY / (float) H};
            case "quick":    return new float[]{rcx / (float) W, quickY / (float) H};
            case "plane":    return new float[]{rcx / (float) W, planeY / (float) H};
            case "ultimate": return new float[]{rcx / (float) W, ultY / (float) H};
            case "fire":     return new float[]{rcx / (float) W, fireY / (float) H};
            case "up":       return new float[]{lcx / (float) W, upY / (float) H};
            case "down":     return new float[]{lcx / (float) W, downY / (float) H};
            case "left":     return new float[]{leftX / (float) W, sideY / (float) H};
            case "right":    return new float[]{rightX / (float) W, sideY / (float) H};
            default:         return new float[]{0.5f, 0.5f};
        }
    }

    private void loadBattleUiLayout()
    {
        battlePos.clear();
        battleCustom.clear();
        // v2：内置按钮恢复为按真实布局计算的默认位置（丢弃旧版估算坐标，自定义按钮保留）
        if (store.battleUiLayoutVer() < 2)
        {
            try
            {
                JSONObject old = new JSONObject(store.battleUiLayout());
                old.remove("builtins");
                store.setBattleUiLayout(old.toString());
            }
            catch (Exception ignored) {}
            store.setBattleUiLayoutVer(2);
        }
        try
        {
            JSONObject root = new JSONObject(store.battleUiLayout());
            JSONObject b = root.optJSONObject("builtins");
            if (b != null)
            {
                for (String id : BUILTIN_IDS)
                {
                    JSONArray a = b.optJSONArray(id);
                    if (a != null && a.length() >= 2)
                        battlePos.put(id, new float[]{(float) a.getDouble(0), (float) a.getDouble(1)});
                }
            }
            JSONArray c = root.optJSONArray("custom");
            if (c != null)
            {
                for (int i = 0; i < c.length(); i++)
                {
                    JSONObject o = c.optJSONObject(i);
                    if (o == null) continue;
                    CustomBtn btn = new CustomBtn();
                    btn.id = o.optString("id", btn.id);
                    btn.label = o.optString("label", "");
                    btn.key = o.optString("key", "");
                    btn.x = (float) o.optDouble("x", 0.5);
                    btn.y = (float) o.optDouble("y", 0.5);
                    battleCustom.add(btn);
                }
            }
        }
        catch (Exception ignored) {}
    }

    private void saveBattleUiLayout()
    {
        try
        {
            JSONObject root = new JSONObject();
            JSONObject b = new JSONObject();
            for (Map.Entry<String, float[]> e : battlePos.entrySet())
            {
                JSONArray a = new JSONArray();
                a.put((double) e.getValue()[0]);
                a.put((double) e.getValue()[1]);
                b.put(e.getKey(), a);
            }
            JSONArray c = new JSONArray();
            for (CustomBtn btn : battleCustom)
            {
                JSONObject o = new JSONObject();
                o.put("id", btn.id);
                o.put("label", btn.label);
                o.put("key", btn.key);
                o.put("x", (double) btn.x);
                o.put("y", (double) btn.y);
                c.put(o);
            }
            root.put("builtins", b);
            root.put("custom", c);
            store.setBattleUiLayout(root.toString());
        }
        catch (Exception ignored) {}
    }

    private int uiW()
    {
        return (root != null && root.getWidth() > 0)
            ? root.getWidth() : getResources().getDisplayMetrics().widthPixels;
    }

    private int uiH()
    {
        return (root != null && root.getHeight() > 0)
            ? root.getHeight() : getResources().getDisplayMetrics().heightPixels;
    }

    private void ensureBattleLayer()
    {
        if (root == null) return;
        if (battleLayer == null || battleLayer.getParent() != root)
        {
            battleLayer = new FrameLayout(this);
            battleLayer.setClickable(false);
            battleLayer.setVisibility(View.GONE);
            root.addView(battleLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            battleViews.clear();
        }
    }

    private Button battleTextButton(String text)
    {
        Button b = new Button(this);
        b.setStateListAnimator(null);
        b.setElevation(0);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x44FFFFFF), battleTextBg(0xCC1A2029), null));
        return b;
    }

    private GradientDrawable battleTextBg(int color)
    {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(10));
        return g;
    }

    /** 自定义按钮同款白色半透明风格；方向键用圆角长方形 */
    private GradientDrawable battleArrowBg(int fill)
    {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(14));
        g.setStroke(dp(1), 0xAAFFFFFF);
        return g;
    }

    /** 方向键视觉样式（不含触控）：实际按钮和编辑器代理共用 */
    private Button battleArrowStyleButton(String text)
    {
        Button b = battleTextButton(text);
        b.setTextSize(20);
        b.setShadowLayer(dp(2), 0, dp(1), 0xAA000000);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF), battleArrowBg(0x40FFFFFF), null));
        return b;
    }

    /** 战斗仪表盘顶部「退出战斗UI」按钮（橙色） */
    private Button battleExitButton()
    {
        Button b = battleTextButton("退出战斗UI");
        b.setTextSize(11);
        b.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFF0812C);
        bg.setCornerRadius(dp(8));
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x44FFFFFF), bg, null));
        return b;
    }

    private Button battleArrowButton(String text, final String arrow)
    {
        Button b = battleArrowStyleButton(text);
        b.setOnTouchListener((v, e) ->
        {
            switch (e.getActionMasked())
            {
                case MotionEvent.ACTION_DOWN:
                    // 按住提亮一档，保留「按住持续移动」的视觉反馈
                    v.setBackground(battleArrowBg(0x66FFFFFF));
                    fireTabArrow(arrow, true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setBackground(new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(0x33FFFFFF),
                        battleArrowBg(0x40FFFFFF), null));
                    fireTabArrow(arrow, false);
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }

    private ImageView battleImageButton(String asset, final char key, String desc)
    {
        ImageView v = new ImageView(this);
        v.setImageBitmap(uiBitmap(asset));
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setContentDescription(desc);
        v.setOnClickListener(x -> fireImageKey(key));
        return v;
    }

    private void addBattleView(String id, View v, int w, int h)
    {
        if (battleLayer == null) return;
        float[] p = battlePos.get(id);
        if (p == null) p = defaultPos(id);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = Math.max(0, Math.min(uiW() - w, (int) (p[0] * uiW() - w / 2f)));
        lp.topMargin = Math.max(0, Math.min(uiH() - h, (int) (p[1] * uiH() - h / 2f)));
        battleLayer.addView(v, lp);
        battleViews.put(id, v);
    }

    private void addBattleCustomView(CustomBtn cb)
    {
        TextView b = new TextView(this);
        b.setText(cb.label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(16);
        b.setGravity(Gravity.CENTER);
        b.setShadowLayer(dp(2), 0, dp(1), 0xAA000000);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0x40FFFFFF);
        g.setStroke(dp(1), 0xAAFFFFFF);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF), g, null));
        b.setElevation(dp(4));
        b.setClickable(true);
        b.setOnClickListener(v ->
        {
            GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
            if (t != null) t.fireCustomKey(cb.key);
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(56), dp(56));
        lp.leftMargin = Math.max(0, Math.min(uiW() - dp(56), (int) (cb.x * uiW() - dp(28))));
        lp.topMargin = Math.max(0, Math.min(uiH() - dp(56), (int) (cb.y * uiH() - dp(28))));
        battleLayer.addView(b, lp);
    }

    /** 战斗仪表盘：按钮全部渲染到全屏悬浮层（可自定义位置），出招表仍在右栏 */
    private void buildBattleRail()
    {
        if (rightRail == null) return;
        battleMode = true;
        GameTab active = activeTabId == null ? null : tabs.get(activeTabId);
        if (active != null) active.setBattleMode(true);
        setArrowsVisible(false);
        rightRail.removeAllViews();
        rightRail.setVisibility(View.VISIBLE);

        if (movesOpen)
        {
            // 顶部留出悬浮的「返回 / 收起出招」按钮高度
            View topSpace = new View(this);
            rightRail.addView(topSpace, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(96)));

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);

            ScrollView scroll = new ScrollView(this);
            LinearLayout list = new LinearLayout(this);
            list.setId(MOVE_LIST_ID);
            list.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(list);
            box.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            Button add = railButton("＋出招");
            add.setOnClickListener(v -> showMoveDialog(null));
            box.addView(add);

            android.widget.CheckBox autoExpand = new android.widget.CheckBox(this);
            autoExpand.setText("自动展开");
            autoExpand.setTextSize(9);
            autoExpand.setTextColor(0xFFD6DBE2);
            autoExpand.setSingleLine(true);
            autoExpand.setIncludeFontPadding(false);
            autoExpand.setPadding(0, dp(4), 0, dp(2));
            autoExpand.setChecked(store.autoExpandMoves());
            autoExpand.setOnCheckedChangeListener((b, on) ->
            {
                store.setAutoExpandMoves(on);
                toast(on ? "轮到出手时会自动展开出招列表" : "已关闭自动展开");
            });
            box.addView(autoExpand);

            rightRail.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            refreshMoveList();
        }

        loadBattleUiLayout();
        ensureBattleLayer();
        battleLayer.removeAllViews();
        battleViews.clear();
        battleLayer.setVisibility(View.VISIBLE);

        addBattleView("back", battleExitButton(), dp(72), dp(40));
        if (movesOpen)
        {
            addBattleView("quick", battleTextButton("收起出招"), dp(72), dp(40));
        }
        else
        {
            ImageView quickImg = new ImageView(this);
            quickImg.setImageBitmap(uiBitmap("ui/quick_moves.png"));
            quickImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
            quickImg.setContentDescription("快捷出招");
            addBattleView("quick", quickImg, dp(72), dp(40));
        }
        addBattleView("left", battleArrowButton("◀", "ArrowLeft"), dp(68), dp(84));
        addBattleView("right", battleArrowButton("▶", "ArrowRight"), dp(68), dp(84));

        // 上下方向键常驻（此前只在列表收起时添加，展开后消失，像“没显示”）
        addBattleView("up", battleArrowButton("▲", "ArrowUp"), dp(72), dp(64));
        addBattleView("down", battleArrowButton("▼", "ArrowDown"), dp(72), dp(64));

        if (!movesOpen)
        {
            addBattleView("plane", battleImageButton("ui/plane_button.png", 'f', "飞机"),
                dp(72), dp(84));
            addBattleView("ultimate", battleImageButton("ui/ultimate_button.png", 'b', "必杀"),
                dp(72), dp(84));
            addBattleView("fire", new FireButtonView(this), dp(84), dp(84));
            for (CustomBtn cb : battleCustom) addBattleCustomView(cb);
        }

        battleViews.get("back").setOnClickListener(v -> showNormalRail());
        battleViews.get("quick").setOnClickListener(v ->
        {
            movesOpen = !movesOpen;
            buildBattleRail();
        });
        updateLeftArrows();
        applyPipChrome();
    }

    // ------------------------------------------------------------ 战斗 UI 编辑器

    /** 打开调节界面：当前战斗画面截图 + 所有按钮代理，可拖动/新增/恢复默认 */
    private void openBattleUiEditor()
    {
        if (uiEditing) return;
        GameTab tab = activeTabId == null ? null : tabs.get(activeTabId);
        if (tab == null)
        {
            toast("先进入游戏标签");
            return;
        }
        if (settingsDialog != null)
        {
            try { settingsDialog.dismiss(); } catch (Exception ignored) {}
            settingsDialog = null;
        }
        if (gameArea == null || rightRail == null)
        {
            GameTab t2 = activeTabId == null ? null : tabs.get(activeTabId);
            if (t2 != null) openTab(t2.account);
        }
        if (gameArea == null)
        {
            toast("先进入游戏界面");
            return;
        }
        editorWasBattle = battleMode;
        buildBattleRail();
        loadBattleUiLayout();
        if (battleLayer != null) battleLayer.setVisibility(View.GONE);
        ui.postDelayed(this::captureForEditor, 250);
    }

    /** 独立战斗 UI 编辑页：左右工具栏保持游戏尺寸，中间用战斗截图居中做背景 */
    private void showBattleUiEditorPage()
    {
        if (uiEditing) return;
        if (settingsDialog != null)
        {
            try { settingsDialog.dismiss(); } catch (Exception ignored) {}
            settingsDialog = null;
        }
        uiEditing = true;
        editorStandalone = true;
        editorHadGame = (gameArea != null && !tabs.isEmpty());
        editorWasBattle = battleMode;

        loadBattleUiLayout();
        editorPos = new HashMap<>();
        for (String id : BUILTIN_IDS)
        {
            float[] p = battlePos.get(id);
            if (p == null) p = defaultPos(id);
            editorPos.put(id, new float[]{p[0], p[1]});
        }
        editorCustom = new ArrayList<>();
        for (CustomBtn c : battleCustom)
        {
            CustomBtn n = new CustomBtn();
            n.id = c.id;
            n.label = c.label;
            n.key = c.key;
            n.x = c.x;
            n.y = c.y;
            editorCustom.add(n);
        }

        root.removeAllViews();
        battleLayer = null;
        battleViews.clear();

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackgroundColor(Color.BLACK);

        // 左栏：与游戏同宽，显示工作台/账号/语音占位
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackgroundColor(0xFF0B0F14);
        left.setPadding(dp(4), dp(6), dp(4), dp(6));

        TextView workbench = new TextView(this);
        workbench.setText("账号列表");
        workbench.setTextColor(Color.WHITE);
        workbench.setTextSize(14);
        workbench.setGravity(Gravity.CENTER);
        workbench.setBackgroundColor(0xFF2A3340);
        workbench.setPadding(0, dp(10), 0, dp(10));
        left.addView(workbench);

        GameTab at = activeTabId == null ? null : tabs.get(activeTabId);
        if (at != null)
        {
            TextView acc = new TextView(this);
            acc.setText((at.account.note == null || at.account.note.isEmpty())
                ? at.account.user : at.account.note);
            acc.setTextColor(Color.WHITE);
            acc.setTextSize(11);
            acc.setGravity(Gravity.CENTER);
            acc.setBackgroundColor(0xCC2A6FD6);
            acc.setPadding(dp(2), dp(8), dp(2), dp(8));
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = dp(6);
            left.addView(acc, alp);
        }

        View spacer = new View(this);
        left.addView(spacer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView mic = new TextView(this);
        mic.setText("语音");
        mic.setTextColor(Color.WHITE);
        mic.setTextSize(12);
        mic.setGravity(Gravity.CENTER);
        GradientDrawable micBg = new GradientDrawable();
        micBg.setCornerRadius(dp(26));
        micBg.setColor(0xCC101318);
        micBg.setStroke(dp(1), 0x33FFFFFF);
        mic.setBackground(micBg);
        left.addView(mic, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        // 中间：战斗截图居中显示（保持比例，不拉伸）
        FrameLayout center = new FrameLayout(this);
        center.setBackgroundColor(Color.BLACK);
        ImageView bg = new ImageView(this);
        try
        {
            bg.setImageBitmap(BitmapFactory.decodeStream(
                getAssets().open("ui/battle_bg.jpg")));
        }
        catch (Exception ignored) {}
        bg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        center.addView(bg, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 右栏：只保留同尺寸深色栏，战斗按钮由悬浮层代理显示
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackgroundColor(0xFF0B0F14);
        right.setPadding(dp(4), dp(6), dp(4), dp(6));

        row.addView(left, new LinearLayout.LayoutParams(dp(80), ViewGroup.LayoutParams.MATCH_PARENT));
        row.addView(center, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        row.addView(right, new LinearLayout.LayoutParams(dp(80), ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(row, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 编辑层：所有战斗按钮代理都在这一层，可拖到任意位置
        editorLayer = new FrameLayout(this);
        editorLayer.setClickable(true);
        root.addView(editorLayer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        for (String id : BUILTIN_IDS) addEditorProxy(id);
        for (CustomBtn cb : editorCustom) addEditorCustomProxy(cb);
        buildEditorToolbar();
    }

    private void captureForEditor()
    {
        if (Build.VERSION.SDK_INT < 26 || root == null || root.getWidth() <= 0)
        {
            showBattleEditor(null);
            return;
        }
        try
        {
            final Bitmap bmp = Bitmap.createBitmap(root.getWidth(), root.getHeight(),
                Bitmap.Config.ARGB_8888);
            PixelCopy.request(getWindow(),
                new Rect(0, 0, bmp.getWidth(), bmp.getHeight()), bmp,
                result -> showBattleEditor(result == PixelCopy.SUCCESS ? bmp : null),
                new Handler(Looper.getMainLooper()));
        }
        catch (Exception e)
        {
            showBattleEditor(null);
        }
    }

    private void showBattleEditor(Bitmap shot)
    {
        if (isFinishing()) return;
        uiEditing = true;

        editorPos = new HashMap<>();
        for (String id : BUILTIN_IDS)
        {
            float[] p = battlePos.get(id);
            if (p == null) p = defaultPos(id);
            editorPos.put(id, new float[]{p[0], p[1]});
        }
        editorCustom = new ArrayList<>();
        for (CustomBtn c : battleCustom)
        {
            CustomBtn n = new CustomBtn();
            n.id = c.id;
            n.label = c.label;
            n.key = c.key;
            n.x = c.x;
            n.y = c.y;
            editorCustom.add(n);
        }

        editorLayer = new FrameLayout(this);
        editorLayer.setClickable(true);
        root.addView(editorLayer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ImageView bg = new ImageView(this);
        if (shot != null) bg.setImageBitmap(shot);
        else bg.setBackgroundColor(0xFF1A2029);
        bg.setScaleType(ImageView.ScaleType.FIT_XY);
        editorLayer.addView(bg, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View scrim = new View(this);
        scrim.setBackgroundColor(0x59000000);
        editorLayer.addView(scrim, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        for (String id : BUILTIN_IDS) addEditorProxy(id);
        for (CustomBtn cb : editorCustom) addEditorCustomProxy(cb);
        buildEditorToolbar();
        log("uiedit", "open shot=" + (shot != null));
    }

    private int[] proxySize(String id)
    {
        switch (id)
        {
            case "back":
            case "quick":    return new int[]{dp(72), dp(40)};
            case "up":
            case "down":     return new int[]{dp(72), dp(64)};
            case "left":
            case "right":    return new int[]{dp(68), dp(84)};
            case "plane":
            case "ultimate": return new int[]{dp(72), dp(84)};
            case "fire":     return new int[]{dp(84), dp(84)};
            default:         return new int[]{dp(56), dp(56)};
        }
    }

    private View makeProxy(String id)
    {
        switch (id)
        {
            case "back":     return battleExitButton();
            case "quick":    return plainImage("ui/quick_moves.png");
            case "up":       return battleArrowStyleButton("▲");
            case "down":     return battleArrowStyleButton("▼");
            case "left":     return battleArrowStyleButton("◀");
            case "right":    return battleArrowStyleButton("▶");
            case "plane":    return plainImage("ui/plane_button.png");
            case "ultimate": return plainImage("ui/ultimate_button.png");
            case "fire":     return plainImage("ui/fire_button.png");
            default:
                return battleTextButton(id);
        }
    }

    private ImageView plainImage(String asset)
    {
        ImageView v = new ImageView(this);
        v.setImageBitmap(uiBitmap(asset));
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return v;
    }

    private void addEditorProxy(final String id)
    {
        View v = makeProxy(id);
        int[] sz = proxySize(id);
        final float[] pos = editorPos.get(id);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sz[0], sz[1]);
        lp.leftMargin = Math.max(0, Math.min(uiW() - sz[0], (int) (pos[0] * uiW() - sz[0] / 2f)));
        lp.topMargin = Math.max(0, Math.min(uiH() - sz[1], (int) (pos[1] * uiH() - sz[1] / 2f)));
        v.setTag("proxy");
        editorLayer.addView(v, lp);
        installEditorDrag(v, pos);
    }

    private void installEditorDrag(final View v, final float[] pos)
    {
        v.setOnTouchListener(new View.OnTouchListener()
        {
            float downX, downY, startLeft, startTop;

            @Override
            public boolean onTouch(View view, MotionEvent e)
            {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
                switch (e.getActionMasked())
                {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startLeft = lp.leftMargin;
                        startTop = lp.topMargin;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                    {
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        lp.leftMargin = (int) Math.max(0,
                            Math.min(uiW() - lp.width, startLeft + dx));
                        lp.topMargin = (int) Math.max(0,
                            Math.min(uiH() - lp.height, startTop + dy));
                        view.setLayoutParams(lp);
                        pos[0] = (lp.leftMargin + lp.width / 2f) / (float) Math.max(1, uiW());
                        pos[1] = (lp.topMargin + lp.height / 2f) / (float) Math.max(1, uiH());
                        return true;
                    }
                    default:
                        return true;
                }
            }
        });
    }

    private void addEditorCustomProxy(final CustomBtn cb)
    {
        TextView v = new TextView(this);
        v.setText(cb.label);
        v.setTextColor(Color.WHITE);
        v.setTextSize(16);
        v.setGravity(Gravity.CENTER);
        v.setShadowLayer(dp(2), 0, dp(1), 0xAA000000);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0x40FFFFFF);
        g.setStroke(dp(1), 0xAAFFFFFF);
        v.setBackground(g);

        final int size = dp(56);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.leftMargin = Math.max(0, Math.min(uiW() - size, (int) (cb.x * uiW() - size / 2f)));
        lp.topMargin = Math.max(0, Math.min(uiH() - size, (int) (cb.y * uiH() - size / 2f)));
        v.setTag("custom");
        editorLayer.addView(v, lp);

        final float[] pos = new float[]{cb.x, cb.y};
        installCustomDrag(v, pos, cb, size);
    }

    /** 自定义按钮：拖动改位置，长按弹确认删除 */
    private void installCustomDrag(final View v, final float[] pos, final CustomBtn cb, final int size)
    {
        final Runnable[] hold = new Runnable[1];
        v.setOnTouchListener(new View.OnTouchListener()
        {
            float downX, downY, startLeft, startTop;
            boolean moved;
            boolean longPressed;

            @Override
            public boolean onTouch(View view, MotionEvent e)
            {
                final FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
                switch (e.getActionMasked())
                {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startLeft = lp.leftMargin;
                        startTop = lp.topMargin;
                        moved = false;
                        longPressed = false;
                        hold[0] = () ->
                        {
                            if (moved || longPressed || !uiEditing || editorLayer == null) return;
                            longPressed = true;
                            NiceDialog.create(MainActivity.this)
                                .title("删除按钮")
                                .message("确定删除「" + cb.label + "」？")
                                .positive("删除", () ->
                                {
                                    if (editorCustom != null) editorCustom.remove(cb);
                                    if (editorLayer != null) editorLayer.removeView(view);
                                })
                                .negative("取消", null)
                                .show();
                        };
                        v.postDelayed(hold[0], 650);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                    {
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (!moved && (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)))
                        {
                            moved = true;
                            v.removeCallbacks(hold[0]);
                        }
                        if (!moved) return true;
                        lp.leftMargin = (int) Math.max(0,
                            Math.min(uiW() - lp.width, startLeft + dx));
                        lp.topMargin = (int) Math.max(0,
                            Math.min(uiH() - lp.height, startTop + dy));
                        view.setLayoutParams(lp);
                        pos[0] = (lp.leftMargin + lp.width / 2f) / (float) Math.max(1, uiW());
                        pos[1] = (lp.topMargin + lp.height / 2f) / (float) Math.max(1, uiH());
                        cb.x = pos[0];
                        cb.y = pos[1];
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.removeCallbacks(hold[0]);
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    private void buildEditorToolbar()
    {
        LinearLayout bar = new LinearLayout(this);
        bar.setTag("toolbar");
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(6), dp(6), dp(6), dp(6));
        bar.setBackgroundColor(0xE61A2029);

        Button save = editorButton("保存", 0xFF2E7D32);
        save.setOnClickListener(v -> saveBattleEditor());
        bar.addView(save, toolbarLp());

        Button cancel = editorButton("取消", 0xFF3A3F47);
        cancel.setOnClickListener(v -> closeBattleEditor());
        bar.addView(cancel, toolbarLp());

        Button reset = editorButton("恢复默认", 0xFF3A3F47);
        reset.setOnClickListener(v -> resetEditorDefaults());
        bar.addView(reset, toolbarLp());

        Button add = editorButton("＋新增", 0xFF2A6FD6);
        add.setOnClickListener(v -> showAddCustomDialog());
        bar.addView(add, toolbarLp());

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.leftMargin = dp(10);
        editorLayer.addView(bar, lp);
    }

    private LinearLayout.LayoutParams toolbarLp()
    {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    private Button editorButton(String text, int color)
    {
        Button b = new Button(this);
        b.setStateListAnimator(null);
        b.setElevation(0);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x44FFFFFF),
            battleTextBg(color), null));
        return b;
    }

    private LinearLayout.LayoutParams weightLp(float weight)
    {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), weight);
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    private void resetEditorDefaults()
    {
        if (editorLayer == null || editorPos == null) return;
        for (String id : BUILTIN_IDS)
        {
            float[] def = defaultPos(id);
            editorPos.put(id, new float[]{def[0], def[1]});
        }
        // 重建代理位置（保留自定义按钮）
        for (int i = editorLayer.getChildCount() - 1; i >= 0; i--)
        {
            Object tag = editorLayer.getChildAt(i).getTag();
            if ("proxy".equals(tag) || "custom".equals(tag) || "toolbar".equals(tag))
                editorLayer.removeViewAt(i);
        }
        for (String id : BUILTIN_IDS) addEditorProxy(id);
        for (CustomBtn cb : editorCustom) addEditorCustomProxy(cb);
        buildEditorToolbar();
        toast("已恢复内置按钮默认位置");
    }

    private void showAddCustomDialog()
    {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(2), dp(2), dp(2), dp(2));

        final EditText label = new EditText(this);
        label.setHint("按钮文字，例如：技能 / 道具");
        box.addView(label);

        final EditText key = new EditText(this);
        key.setHint("发送的按键：单个字符，或 Space/Enter/F1");
        box.addView(key);

        TextView hint = new TextView(this);
        hint.setText("手机不方便输入的按键，点选填入：");
        hint.setTextColor(0xFF8FA3BF);
        hint.setTextSize(12);
        hint.setPadding(0, dp(10), 0, dp(4));
        box.addView(hint);

        String[] keys = {"Space", "Enter", "Tab", "Escape", "Backspace", "Delete",
            "ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight",
            "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"};
        LinearLayout row = null;
        for (int i = 0; i < keys.length; i++)
        {
            if (i % 4 == 0)
            {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                box.addView(row);
            }
            final String k = keys[i];
            Button b = new Button(this);
            b.setText(k);
            b.setTextSize(11);
            b.setAllCaps(false);
            b.setTextColor(Color.WHITE);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setPadding(0, 0, 0, 0);
            b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x44FFFFFF),
                battleTextBg(0xFF2A3340), null));
            b.setOnClickListener(v -> key.setText(k));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            row.addView(b, lp);
        }

        NiceDialog.create(this)
            .title("新增战斗按钮")
            .content(box)
            .positive("添加", () ->
            {
                String k = key.getText().toString().trim();
                if (k.isEmpty())
                {
                    toast("请填写按键内容");
                    return;
                }
                CustomBtn cb = new CustomBtn();
                cb.key = k;
                cb.label = label.getText().toString().trim();
                if (cb.label.isEmpty()) cb.label = k;
                cb.x = 0.5f;
                cb.y = 0.5f;
                editorCustom.add(cb);
                if (editorLayer != null) addEditorCustomProxy(cb);
            })
            .negative("取消", null)
            .show();
    }

    private void saveBattleEditor()
    {
        battlePos.clear();
        for (Map.Entry<String, float[]> e : editorPos.entrySet())
            battlePos.put(e.getKey(), new float[]{e.getValue()[0], e.getValue()[1]});
        battleCustom.clear();
        battleCustom.addAll(editorCustom);
        saveBattleUiLayout();
        closeBattleEditor();
        toast("战斗UI已保存");
    }

    private void closeBattleEditor()
    {
        uiEditing = false;
        editorPos = null;
        editorCustom = null;
        if (editorLayer != null)
        {
            try { root.removeView(editorLayer); } catch (Exception ignored) {}
            editorLayer = null;
        }
        if (editorStandalone)
        {
            editorStandalone = false;
            boolean hadGame = editorHadGame;
            editorHadGame = false;
            boolean wasBattle = editorWasBattle;

            root.removeAllViews();
            gameArea = null;
            leftRail = null;
            rightRail = null;
            battleLayer = null;
            battleViews.clear();

            if (hadGame && !tabs.isEmpty())
            {
                buildGameViews();
                if (activeTabId != null) activateTab(activeTabId, false);
                if (wasBattle) buildBattleRail();
            }
            else
            {
                buildLauncher();
            }
            return;
        }
        if (editorWasBattle)
        {
            buildBattleRail();
        }
        else
        {
            showNormalRail();
        }
    }

    /** 上下方向键：按住发 keydown，松开发 keyup；按下变色 */
    private Button arrowHoldButton(String text, final String arrow)
    {
        Button b = railButton(text);
        b.setTextSize(22);
        b.setBackgroundColor(0xFF1A2029);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(64));
        lp.setMargins(0, dp(4), 0, 0);
        b.setLayoutParams(lp);
        b.setOnTouchListener((v, e) ->
        {
            switch (e.getActionMasked())
            {
                case MotionEvent.ACTION_DOWN:
                    v.setBackgroundColor(0x803A6EA5);
                    fireTabArrow(arrow, true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setBackgroundColor(0xFF1A2029);
                    fireTabArrow(arrow, false);
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }

    /** 旧左栏上下键已由战斗悬浮层替代，这里保持隐藏 */
    private void updateLeftArrows()
    {
        if (arrowUp != null) arrowUp.setVisibility(View.GONE);
        if (arrowDown != null) arrowDown.setVisibility(View.GONE);
    }

    /** 左右方向键（旧版游戏区两侧按键；现由悬浮层替代，仅保留隐藏占位） */
    private Button sideArrowButton(String text, final String arrow)
    {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(24);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setPadding(0, 0, 0, 0);
        b.setBackgroundColor(0x66000000);
        b.setOnTouchListener((v, e) ->
        {
            switch (e.getActionMasked())
            {
                case MotionEvent.ACTION_DOWN:
                    v.setBackgroundColor(0xCC3A6EA5);
                    fireTabArrow(arrow, true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setBackgroundColor(0x66000000);
                    fireTabArrow(arrow, false);
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }

    private void setArrowsVisible(boolean on)
    {
        if (arrowLeft != null) arrowLeft.setVisibility(on ? View.VISIBLE : View.GONE);
        if (arrowRight != null) arrowRight.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private void fireTabArrow(String arrow, boolean down)
    {
        GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
        if (t == null) return;
        if (down) t.fireArrowDown(arrow);
        else t.fireArrowUp(arrow);
    }

    private Bitmap skillIcon(int n)
    {
        if (n < 1 || n > 8) n = 1;
        return uiBitmap("ui/skills/" + n + ".png");
    }

    /** 技能图标 + 右上角蓝色描白边数字（与游戏内快捷键栏一致） */
    private class SkillIconView extends View
    {
        private final Bitmap icon;
        private final String num;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF dst = new RectF();
        private final RectF borderRect = new RectF();

        SkillIconView(int n)
        {
            super(MainActivity.this);
            icon = skillIcon(n);
            num = String.valueOf(n);
            fill.setColor(0xFF2E9BFF);
            fill.setTextAlign(Paint.Align.RIGHT);
            fill.setTypeface(Typeface.DEFAULT_BOLD);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(Color.WHITE);
            stroke.setTextAlign(Paint.Align.RIGHT);
            stroke.setTypeface(Typeface.DEFAULT_BOLD);
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(1f);
            border.setColor(0x99B8C6DA);
        }

        @Override
        protected void onDraw(Canvas c)
        {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float pad = Math.min(w, h) * 0.04f;
            dst.set(pad, pad, w - pad, h - pad);
            if (icon != null) c.drawBitmap(icon, null, dst, null);
            // 1px 浅灰圆角边框（所有使用技能图标的位置统一）
            float rad = Math.min(w, h) * 0.16f;
            borderRect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f);
            c.drawRoundRect(borderRect, rad, rad, border);
            float ts = Math.min(w, h) * 0.40f;
            fill.setTextSize(ts);
            stroke.setTextSize(ts);
            stroke.setStrokeWidth(ts * 0.16f);
            float x = w - pad * 0.6f;
            float y = ts * 0.98f;
            c.drawText(num, x, y, stroke);
            c.drawText(num, x, y, fill);
        }
    }

    private void refreshMoveList()
    {
        if (rightRail == null) return;
        LinearLayout list = rightRail.findViewById(MOVE_LIST_ID);
        if (list == null) return;
        list.removeAllViews();

        List<AccountStore.Move> moves = store.listMoves();
        if (moves.isEmpty())
        {
            TextView empty = new TextView(this);
            empty.setText("还没有出招\n点下面「＋出招」添加");
            empty.setTextColor(0xFF8FA3BF);
            empty.setTextSize(11);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(2), dp(12), dp(2), dp(12));
            list.addView(empty, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        for (AccountStore.Move m : moves)
        {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            GradientDrawable cg = new GradientDrawable();
            cg.setColor(0xFF1A2029);
            cg.setCornerRadius(dp(8));
            card.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF), cg, null));
            card.setPadding(0, dp(1), 0, dp(1));

            String seq = m.seq == null ? "" : m.seq;
            LinearLayout row = null;
            for (int i = 0; i < seq.length(); i++)
            {
                if (i % 3 == 0)
                {
                    row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_HORIZONTAL);
                    card.addView(row);
                }
                SkillIconView iv = new SkillIconView(seq.charAt(i) - '0');
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(25), dp(25));
                ilp.setMargins(dp(1), dp(1), dp(1), dp(1));
                row.addView(iv, ilp);
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(8), 0, 0);
            card.setLayoutParams(lp);
            card.setOnClickListener(v -> playMove(m.seq));
            card.setOnLongClickListener(v ->
            {
                showMoveMenu(m);
                return true;
            });
            list.addView(card);
        }
    }

    /** 新增/编辑出招：点选 1~8 技能图标组合（可重复），点框内图标移除 */
    private void showMoveDialog(final AccountStore.Move edit)
    {
        final StringBuilder seq = new StringBuilder(edit == null ? "" : edit.seq);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(2), dp(2), dp(2), dp(2));

        TextView head = new TextView(this);
        head.setText("出招顺序（最多 10 步）");
        head.setTextColor(0xFF8FA3BF);
        head.setTextSize(12);
        box.addView(head);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        final LinearLayout picked = new LinearLayout(this);
        picked.setOrientation(LinearLayout.HORIZONTAL);
        picked.setGravity(Gravity.CENTER_VERTICAL);
        picked.setMinimumHeight(dp(54));
        picked.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable pg = new GradientDrawable();
        pg.setColor(0xFF101318);
        pg.setCornerRadius(dp(10));
        picked.setBackground(pg);
        hs.addView(picked, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams hslp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hslp.topMargin = dp(6);
        box.addView(hs, hslp);

        TextView pickLabel = new TextView(this);
        pickLabel.setText("选择技能（点击添加，点击上方图标移除）");
        pickLabel.setTextColor(0xFF8FA3BF);
        pickLabel.setTextSize(12);
        pickLabel.setPadding(0, dp(12), 0, dp(4));
        box.addView(pickLabel);

        final Runnable[] refresh = new Runnable[1];
        refresh[0] = () ->
        {
            picked.removeAllViews();
            if (seq.length() == 0)
            {
                TextView hint = new TextView(this);
                hint.setText("还没有选择技能");
                hint.setTextColor(0xFF66788F);
                hint.setTextSize(12);
                hint.setPadding(dp(8), 0, 0, 0);
                picked.addView(hint);
                return;
            }
            for (int i = 0; i < seq.length(); i++)
            {
                final int idx = i;
                SkillIconView iv = new SkillIconView(seq.charAt(i) - '0');
                iv.setOnClickListener(v ->
                {
                    seq.deleteCharAt(idx);
                    refresh[0].run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
                lp.setMargins(dp(2), 0, dp(2), 0);
                picked.addView(iv, lp);
            }
        };

        for (int r = 0; r < 2; r++)
        {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 4; c++)
            {
                final int n = r * 4 + c + 1;
                SkillIconView iv = new SkillIconView(n);
                iv.setOnClickListener(v ->
                {
                    if (seq.length() >= 10)
                    {
                        toast("最多 10 步");
                        return;
                    }
                    seq.append(n);
                    refresh[0].run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(46));
                lp.setMargins(dp(5), dp(5), dp(5), dp(5));
                row.addView(iv, lp);
            }
            box.addView(row);
        }
        refresh[0].run();

        NiceDialog.create(this)
            .title(edit == null ? "新增出招" : "编辑出招")
            .content(box)
            .positive("保存", () ->
            {
                if (seq.length() == 0)
                {
                    toast("请至少选择一个技能");
                    return;
                }
                store.saveMove(edit == null ? null : edit.id, seq.toString());
                refreshMoveList();
                toast("已保存出招");
            })
            .negative("取消", null)
            .show();
    }

    private void showMoveMenu(final AccountStore.Move m)
    {
        NiceDialog.create(this)
            .title("出招（" + (m.seq == null ? 0 : m.seq.length()) + " 步）")
            .items(new String[]{"编辑", "删除"}, which ->
            {
                if (which == 0)
                {
                    showMoveDialog(m);
                }
                else
                {
                    NiceDialog.create(this)
                        .title("删除出招")
                        .message("确定删除这条出招？")
                        .positive("删除", () ->
                        {
                            store.removeMove(m.id);
                            refreshMoveList();
                        })
                        .negative("取消", null)
                        .show();
                }
            })
            .negative("取消", null)
            .show();
    }

    /** 依次派发数字键，间隔 50ms */
    private void playMove(String seq)
    {
        stopMove();
        final GameTab tab = activeTabId == null ? null : tabs.get(activeTabId);
        if (tab == null)
        {
            toast("先进入游戏标签");
            return;
        }
        final String digits = seq == null ? "" : seq.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return;
        // 选完出招自动收起列表，恢复上下方向键；本回合不再自动展开
        GameTab moveTab = activeTabId == null ? null : tabs.get(activeTabId);
        if (moveTab != null) moveTab.autoExpandDone = true;
        if (movesOpen)
        {
            movesOpen = false;
            buildBattleRail();
        }
        final int[] index = {0};
        moveTask = new Runnable()
        {
            @Override
            public void run()
            {
                if (index[0] >= digits.length())
                {
                    moveTask = null;
                    return;
                }
                tab.fireDigit(digits.charAt(index[0]++));
                ui.postDelayed(this, 100);
            }
        };
        toast("出招：" + digits);
        ui.post(moveTask);
    }

    private void stopMove()
    {
        if (moveTask != null)
        {
            ui.removeCallbacks(moveTask);
            moveTask = null;
        }
    }

    /** 退出战斗仪表盘，恢复普通工具栏 */
    private void showNormalRail()
    {
        stopMove();
        buildRightRail();
    }

    private final java.util.HashMap<String, Bitmap> uiBitmaps = new java.util.HashMap<>();

    private Bitmap uiBitmap(String name)
    {
        Bitmap b = uiBitmaps.get(name);
        if (b != null) return b;
        try
        {
            b = BitmapFactory.decodeStream(getAssets().open(name));
            if (b != null) uiBitmaps.put(name, b);
        }
        catch (Exception ignored) {}
        return b;
    }

    /** 图片快捷键：点击发送指定字母 */
    private ImageView createKeyImageButton(String asset, final char key, String desc)
    {
        ImageView v = new ImageView(this);
        v.setImageBitmap(uiBitmap(asset));
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setContentDescription(desc);
        v.setOnTouchListener((view, e) ->
        {
            switch (e.getActionMasked())
            {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.93f).scaleY(0.93f).setDuration(80).start();
                    return true;
                case MotionEvent.ACTION_UP:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(100).start();
                    fireImageKey(key);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(100).start();
                    return true;
                default:
                    return true;
            }
        });
        return v;
    }

    private void fireImageKey(char c)
    {
        GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
        if (t == null) return;
        t.fireLetter(c);
        log("key", "image key " + c);
    }

    /** 圆形发射键：按住 = 空格按下（蓄力），松开 = 空格抬起（发射）。
     *  若 assets/ui/fire_button.png 存在则用它，否则代码绘制火焰圆环。 */
    private class FireButtonView extends View
    {
        private final Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF artRect = new RectF();
        private Bitmap art;
        private boolean pressed;
        private float cx, cy, radius;

        FireButtonView(Context ctx)
        {
            super(ctx);
            try
            {
                art = BitmapFactory.decodeStream(ctx.getAssets().open("ui/fire_button.png"));
            }
            catch (Exception ignored) {}
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(dp(2));
            ringPaint.setColor(0xFFFFD27A);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextSize(dp(17));
            textPaint.setShadowLayer(dp(2), 0, dp(1), 0xFF5C1200);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh)
        {
            cx = w / 2f;
            cy = h / 2f;
            radius = Math.min(w, h) / 2f - dp(3);
        }

        @Override
        protected void onDraw(Canvas canvas)
        {
            float r = radius * (pressed ? 0.93f : 1f);
            if (art != null)
            {
                artRect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawBitmap(art, null, artRect, circlePaint);
            }
            else
            {
                circlePaint.setShader(new RadialGradient(cx, cy - r * 0.15f, r * 1.2f,
                    new int[]{0xFFFFF3B8, 0xFFFFA12E, 0xFFE2400C, 0xFF7A1700},
                    new float[]{0f, 0.42f, 0.78f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, r, circlePaint);
                circlePaint.setShader(null);
                canvas.drawCircle(cx, cy, r, ringPaint);
                Paint hl = new Paint(Paint.ANTI_ALIAS_FLAG);
                hl.setColor(0x55FFFFFF);
                canvas.drawCircle(cx - r * 0.28f, cy - r * 0.32f, r * 0.24f, hl);
            }
            if (art == null)
            {
                float baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f;
                canvas.drawText("开火", cx, baseline, textPaint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e)
        {
            GameTab tab = activeTabId == null ? null : tabs.get(activeTabId);
            switch (e.getActionMasked())
            {
                case MotionEvent.ACTION_DOWN:
                    pressed = true;
                    invalidate();
                    if (tab != null) tab.fireKeyDown("Space");
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!pressed) return true;
                    pressed = false;
                    invalidate();
                    if (tab != null) tab.fireKeyUp("Space");
                    return true;
                default:
                    return true;
            }
        }
    }

    // ------------------------------------------------------------ 语音聊天输入

    /** 右侧「语音」按钮：点一次开始录音，再点一次结束并识别，结果填入游戏聊天框。 */
    private void toggleVoice()
    {
        if (!store.voiceEnabled())
        {
            toast("语音输入未启用（设置 → 语音设置）");
            return;
        }
        if (!requireAsrModel()) return;
        if (voiceRecorder != null && voiceRecorder.isRecording())
        {
            stopVoiceAndTranscribe();
            return;
        }
        if (activeTabId == null || tabs.get(activeTabId) == null)
        {
            toast("先进入游戏标签");
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
        {
            voicePendingStart = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            return;
        }
        startVoiceRecording();
    }

    private void startVoiceRecording()
    {
        GameTab tab = activeTabId == null ? null : tabs.get(activeTabId);
        if (tab == null) { toast("先进入游戏标签"); return; }

        VoiceRecorder r = new VoiceRecorder();
        if (!r.start(() -> ui.post(this::stopVoiceAndTranscribe)))
        {
            toast("无法开始录音（检查麦克风权限或是否被占用）");
            return;
        }
        voiceRecorder = r;
        voiceTabId = tab.account.id;
        hideImeNow();
        if (voiceButton != null) voiceButton.setText("录音中");
        toast("录音中：先在游戏里点一下聊天框，说完再点「录音中」");
        tickVoice();
    }

    /** 录音时长刷新（右侧按钮文字） */
    private void tickVoice()
    {
        VoiceRecorder r = voiceRecorder;
        if (r == null || !r.isRecording()) return;
        if (voiceButton != null)
        {
            long s = r.seconds();
            voiceButton.setText(s < 10 ? ("录音 0" + s + "s") : ("录音 " + s + "s"));
        }
        ui.postDelayed(this::tickVoice, 500);
    }

    private void stopVoiceAndTranscribe()
    {
        VoiceRecorder r = voiceRecorder;
        voiceRecorder = null;
        if (voiceButton != null) voiceButton.setText("语音");
        if (r == null) return;

        final byte[] wav = r.stop();
        if (wav == null || wav.length < 2000) { toast("没录到声音"); return; }

        final GameTab tab = voiceTabId == null ? null : tabs.get(voiceTabId);
        toast("识别中…");
        new Thread(() ->
        {
            try
            {
                long t0 = System.currentTimeMillis();
                if (!LocalAsr.isReady()) ui.post(() -> toast("首次加载本地模型…"));
                LocalAsr.init(MainActivity.this);
                String text = LocalAsr.recognizeWav(wav);
                log("voice", "asr local " + (System.currentTimeMillis() - t0) + "ms");
                final String clean = text == null ? ""
                    : text.trim().replace('\r', ' ').replace('\n', ' ');
                ui.post(() ->
                {
                    if (clean.isEmpty()) { toast("没识别到语音内容"); return; }
                    if (tab == null) { toast("标签已关闭；识别结果：" + clean); return; }
                    tab.injectText(clean);
                    log("voice", tab.account.user + " fill -> " + clean);
                    toast("已填入聊天框：" + clean);
                });
            }
            catch (Exception e)
            {
                log("voice", "asr fail " + e);
                final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                ui.post(() -> showVoiceOverlayMessage("识别失败：" + msg));
            }
        }, "asr").start();
    }

    private void cancelVoice()
    {
        if (voiceRecorder != null)
        {
            voiceRecorder.cancel();
            voiceRecorder = null;
        }
        if (voiceButton != null) voiceButton.setText("语音");
    }

    /** 读取 assets 下的小文件（调试自测用） */
    private byte[] readAsset(String name) throws Exception
    {
        java.io.InputStream in = getAssets().open(name);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toByteArray();
    }

    // ------------------------------------------------------------ 左下角麦克风 / 按钮样式

    private String currentTurnAction()
    {
        GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
        return t == null || t.turnAction == null ? "switch" : t.turnAction;
    }

    /** 回合按钮：切换=蓝，P=绿，自埋=红 */
    private void styleTurnButton(Button b, String action)
    {
        if (b == null) return;
        boolean pass = "pass".equals(action);
        boolean dig = "dig".equals(action);
        b.setText(dig ? "回合·埋" : (pass ? "回合·P" : "回合·切"));
        b.setTextColor(Color.WHITE);
        setButtonBg(b, behaviorColor(action));
    }

    private void setButtonBg(Button b, int color)
    {
        b.setBackgroundColor(color);
        android.graphics.drawable.Drawable bg = b.getBackground();
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x66FFFFFF), bg, null));
    }

    private void addRipple(Button b)
    {
        android.graphics.drawable.Drawable bg = b.getBackground();
        if (bg instanceof android.graphics.drawable.RippleDrawable) return;
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x66FFFFFF), bg, null));
    }

    /** 左栏底部键盘按钮：图标 + 「键盘」，点击调起/收起系统输入法（与麦克风同款） */
    private Button createKeyboardButton()
    {
        Button b = new Button(this);
        b.setText("键盘");
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        int iconId = getResources().getIdentifier("ic_keyboard", "drawable", getPackageName());
        if (iconId != 0)
        {
            android.graphics.drawable.Drawable icon = getResources().getDrawable(iconId);
            icon.setBounds(0, 0, dp(20), dp(20));
            b.setCompoundDrawables(icon, null, null, null);
            b.setCompoundDrawablePadding(dp(6));
        }
        android.graphics.drawable.GradientDrawable pill =
            new android.graphics.drawable.GradientDrawable();
        pill.setCornerRadius(dp(26));
        pill.setColor(0xCC101318);
        pill.setStroke(dp(1), 0x33FFFFFF);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x66FFFFFF), pill, null));
        b.setStateListAnimator(null);
        b.setElevation(0);
        b.setOnClickListener(v -> toggleGameKeyboard());
        return b;
    }

    /** 调起/收起当前标签的游戏输入法（小窗输入法，不遮挡画面） */
    private void toggleGameKeyboard()
    {
        GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
        if (t == null)
        {
            toast("先进入游戏");
            return;
        }
        t.toggleIme();
    }

    /** 左栏底部麦克风：图标 + 「语音」文字，按住说话 */
    private Button createMicButton()
    {
        Button b = new Button(this);
        b.setText("语音");
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        int micIcon = getResources().getIdentifier("ic_mic", "drawable", getPackageName());
        android.graphics.drawable.Drawable icon = getResources().getDrawable(micIcon);
        icon.setBounds(0, 0, dp(20), dp(20));
        b.setCompoundDrawables(icon, null, null, null);
        b.setCompoundDrawablePadding(dp(6));
        android.graphics.drawable.GradientDrawable pill =
            new android.graphics.drawable.GradientDrawable();
        pill.setCornerRadius(dp(26));
        pill.setColor(0xCC101318);
        pill.setStroke(dp(1), 0x33FFFFFF);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x66FFFFFF), pill, null));
        b.setStateListAnimator(null);
        b.setElevation(0);
        micNormalBg = b.getBackground();
        b.setOnTouchListener((v, e) ->
        {
            switch (e.getActionMasked())
            {
                case MotionEvent.ACTION_DOWN:
                    micDownY = e.getRawY();
                    micCancelArmed = false;
                    startMicRecording();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (micRecorder != null && micRecorder.isRecording())
                    {
                        boolean armed = e.getRawY() < micDownY - dp(90);
                        if (armed != micCancelArmed)
                        {
                            micCancelArmed = armed;
                            updateVoiceOverlayCancel(armed);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (micCancelArmed) cancelMicRecording();
                    else stopMicAndRecognize();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    cancelMicRecording();
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }

    private android.graphics.drawable.GradientDrawable micBg(int color)
    {
        android.graphics.drawable.GradientDrawable g =
            new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(dp(26));
        g.setColor(color);
        return g;
    }

    /** 录音遮罩：中间圆角方块 + 麦克风 + 提示文字 */
    private void showVoiceOverlay()
    {
        if (voiceOverlay != null) return;
        FrameLayout mask = new FrameLayout(this);
        mask.setBackgroundColor(0x99000000);
        mask.setClickable(false);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackground(micBg(0xE61A2029));
        card.setPadding(dp(12), dp(14), dp(12), dp(14));

        ImageView icon = new ImageView(this);
        int micIcon = getResources().getIdentifier("ic_mic", "drawable", getPackageName());
        icon.setImageResource(micIcon);
        icon.setColorFilter(Color.WHITE);
        card.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView timer = new TextView(this);
        timer.setText("讲话中.");
        timer.setTextColor(Color.WHITE);
        timer.setTextSize(16);
        timer.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(6);
        card.addView(timer, tlp);

        LinearLayout bars = new LinearLayout(this);
        bars.setOrientation(LinearLayout.HORIZONTAL);
        bars.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        VoiceBars: {
            int[] heights = {dp(10), dp(16), dp(22)};
            voiceBars = new View[3];
            for (int i = 0; i < 3; i++)
            {
                View bar = new View(this);
                bar.setBackgroundColor(0x553A4250);
                LinearLayout.LayoutParams blp =
                    new LinearLayout.LayoutParams(dp(10), heights[i]);
                blp.setMargins(dp(3), 0, dp(3), 0);
                bars.addView(bar, blp);
                voiceBars[i] = bar;
            }
        }
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(24));
        llp.topMargin = dp(6);
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(bars, llp);

        TextView hint = new TextView(this);
        hint.setText("松手发送 · 上滑取消");
        hint.setTextColor(0xFFB8C6DA);
        hint.setTextSize(11);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(6);
        card.addView(hint, hlp);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(dp(170), dp(170));
        clp.gravity = Gravity.CENTER;
        mask.addView(card, clp);
        root.addView(mask, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        voiceOverlay = mask;
        voiceOverlayCard = card;
        voiceTimer = timer;

        voiceHint = hint;
        mask.setAlpha(0f);
        card.setScaleX(0.85f);
        card.setScaleY(0.85f);
        mask.animate().alpha(1f).setDuration(120).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(150).start();
        ui.postDelayed(voiceUiTick, 100);
    }

    private void updateVoiceOverlayCancel(boolean cancel)
    {
        if (voiceHint != null) voiceHint.setText(cancel ? "松开取消" : "松手发送 · 上滑取消");
        if (voiceOverlayCard != null)
            voiceOverlayCard.setBackground(micBg(cancel ? 0xE68B2E2E : 0xE61A2029));
    }

    private void hideVoiceOverlay()
    {
        final FrameLayout o = voiceOverlay;
        voiceOverlay = null;
        voiceOverlayCard = null;
        voiceOverlayTitle = null;
        voiceTimer = null;
        voiceBars = null;
        voiceHint = null;
        ui.removeCallbacks(voiceUiTick);
        if (o == null) return;
        o.animate().alpha(0f).setDuration(100).withEndAction(() ->
        {
            try { root.removeView(o); } catch (Exception ignored) {}
        }).start();
    }

    private void restoreMicButton()
    {
        if (micButton != null)
        {
            micButton.setText("语音");
            if (micNormalBg != null) micButton.setBackground(micNormalBg);
        }
    }

    private void restoreMicUi()
    {
        restoreMicButton();
        hideVoiceOverlay();
    }

    private void cancelMicRecording()
    {
        VoiceRecorder r = micRecorder;
        micRecorder = null;
        if (r != null)
        {
            r.cancel();
            log("voice", "mic cancelled (slide up)");
        }
        restoreMicUi();
    }

    /** 发送识别文字：先确认/获取聊天输入框焦点，再推文字，最后回车发送 */
    private void sendVoiceText(final GameTab tab, final String text)
    {
        if (tab == null)
        {
            log("voice", "send abort: tab closed");
            return;
        }
        final boolean[] openedByEnter = {false};
        acquireChatFocus(tab, openedByEnter, 0, () ->
        {
            log("voice", tab.account.user + " focus ready, push text=" + text
                + (openedByEnter[0] ? " (opened by Enter)" : ""));
            tab.injectText(text);
            ui.postDelayed(() ->
            {
                tab.fireKey("Enter");   // 发送
                if (openedByEnter[0])
                {
                    // 输入框是回车调起的：发送后再回车关闭
                    ui.postDelayed(() -> tab.fireKey("Enter"), 400);
                }
            }, 400);
        });
    }

    /** 拿焦点：已聚焦直接推；否则回车调起并轮询 edit 焦点，拿到后再推文字 */
    private void acquireChatFocus(final GameTab tab, final boolean[] openedByEnter,
                                  final int attempt, final Runnable onReady)
    {
        tab.checkChatInputFocused(focused ->
        {
            log("voice", "focus check #" + attempt + " -> " + focused);
            if (focused)
            {
                onReady.run();
                return;
            }
            if (attempt == 0)
            {
                openedByEnter[0] = true;
                tab.fireKey("Enter");   // 调起输入框（同时等于先拿焦点）
            }
            if (attempt >= 15)
            {
                log("voice", "focus timeout after Enter, inject anyway");
                onReady.run();
                return;
            }
            ui.postDelayed(() -> acquireChatFocus(tab, openedByEnter, attempt + 1, onReady), 100);
        });
    }

    /** 语音识别前检查模型，未下载则引导去设置里下载 */
    private boolean requireAsrModel()
    {
        if (LocalAsr.hasModel(this)) return true;
        NiceDialog.create(this)
            .title("语音模型未下载")
            .message("本地语音识别需要约 230MB 的 SenseVoice 模型。\n"
                + "请到 设置 → 语音设置，点击「下载语音模型」。")
            .positive("去设置", this::showSettings)
            .negative("取消", null)
            .show();
        return false;
    }

    private void startMicRecording()
    {
        if (!store.voiceEnabled())
        {
            toast("语音输入未启用（设置 → 语音设置）");
            return;
        }
        if (micRecorder != null && micRecorder.isRecording()) return;
        GameTab tab = activeTabId == null ? null : tabs.get(activeTabId);
        if (tab == null)
        {
            toast("先进入游戏标签");
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
        {
            pendingMicStart = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            toast("请允许麦克风权限后再按住说话");
            return;
        }
        VoiceRecorder r = new VoiceRecorder();
        if (!r.start(() -> ui.post(this::stopMicAndRecognize)))
        {
            toast("无法开始录音（检查麦克风权限或是否被占用）");
            return;
        }
        micRecorder = r;
        micTabId = tab.account.id;
        hideImeNow();
        micCancelArmed = false;
        if (micButton != null)
        {
            micButton.setText("录音中");
            micButton.setBackground(micBg(0xFF2E7D32));
        }
        showVoiceOverlay();
    }

    private void stopMicAndRecognize()
    {
        VoiceRecorder r = micRecorder;
        micRecorder = null;
        restoreMicButton();
        if (r == null)
        {
            hideVoiceOverlay();
            return;
        }
        byte[] wav = r.stop();
        if (wav == null || wav.length < 2000)
        {
            showVoiceOverlayMessage("没录到声音");
            return;
        }
        final GameTab tab = micTabId == null ? null : tabs.get(micTabId);
        showVoiceOverlayMessage("识别中…");
        new Thread(() ->
        {
            try
            {
                if (!LocalAsr.isReady()) ui.post(() -> toast("首次加载本地模型…"));
                LocalAsr.init(MainActivity.this);
                String text = LocalAsr.recognizeWav(wav);
                ui.post(() -> showVoiceResultInOverlay(tab, text));
            }
            catch (Exception e)
            {
                final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                ui.post(() -> toast("识别失败：" + msg));
            }
        }, "asr-mic").start();
    }

    /** 遮罩内显示一行状态（识别中/失败/没声音），附「取消」 */
    private void showVoiceOverlayMessage(String message)
    {
        if (voiceOverlayCard == null) return;
        LinearLayout card = voiceOverlayCard;
        card.removeAllViews();
        card.setGravity(Gravity.CENTER);
        TextView tv = new TextView(this);
        tv.setText(message);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(14);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(4), dp(8), dp(8));
        card.addView(tv);
        Button cancel = overlayButton("取消", 0xFF3A3F47);
        cancel.setOnClickListener(v -> hideVoiceOverlay());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(120), dp(40));
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(cancel, clp);
    }

    /** 遮罩内展示识别结果，发送/取消都在遮罩里完成 */
    private void showVoiceResultInOverlay(final GameTab tab, String text)
    {
        if (voiceOverlay == null || voiceOverlayCard == null)
        {
            showVoiceRecognitionDialog(tab, text);
            return;
        }
        final String out = text == null ? "" : text.trim().replace('\r', ' ').replace('\n', ' ');
        LinearLayout card = voiceOverlayCard;
        card.removeAllViews();
        card.setGravity(Gravity.CENTER);
        card.setBackground(micBg(0xE61A2029));

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
        lp.width = dp(320);
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        card.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText("识别结果");
        title.setTextColor(0xFFB8C6DA);
        title.setTextSize(12);
        title.setGravity(Gravity.CENTER);
        card.addView(title);

        ScrollView sv = new ScrollView(this);
        TextView result = new TextView(this);
        result.setText(out.isEmpty() ? "没识别到内容" : out);
        result.setTextColor(Color.WHITE);
        result.setTextSize(15);
        result.setTextIsSelectable(true);
        result.setPadding(dp(4), dp(6), dp(4), dp(6));
        sv.addView(result);
        LinearLayout.LayoutParams svp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(120));
        svp.topMargin = dp(4);
        card.addView(sv, svp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(8);
        card.addView(row, rowLp);

        Button cancel = overlayButton("取消", 0xFF3A3F47);
        cancel.setOnClickListener(v -> hideVoiceOverlay());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        clp.setMargins(dp(4), 0, dp(4), 0);
        row.addView(cancel, clp);

        if (!out.isEmpty())
        {
            Button send = overlayButton("发送", 0xFF2E7D32);
            send.setOnClickListener(v ->
            {
                sendVoiceText(tab, out);
                hideVoiceOverlay();
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            slp.setMargins(dp(4), 0, dp(4), 0);
            row.addView(send, slp);
        }
    }

    private Button overlayButton(String text, int color)
    {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackgroundColor(color);
        addRipple(b);
        return b;
    }

    /** 识别结果：发送=填入聊天框并回车，取消=丢弃 */
    private void showVoiceRecognitionDialog(final GameTab tab, String text)
    {
        String out = text == null ? "" : text.trim().replace('\r', ' ').replace('\n', ' ');
        if (out.isEmpty())
        {
            toast("没识别到内容");
            return;
        }
        TextView view = new TextView(this);
        view.setText(out);
        view.setTextColor(C_TEXT);
        view.setTextSize(18);
        view.setPadding(dp(24), dp(16), dp(24), dp(16));
        view.setTextIsSelectable(true);
        NiceDialog.create(this)
            .title("语音识别结果")
            .content(view)
            .positive("发送", () -> sendVoiceText(tab, out))
            .negative("取消", null)
            .show();
    }

    // ------------------------------------------------------------ 语音转文字测试

    /** 按住说话：开始录音（语音设置页的测试按钮） */
    private void startVoiceTest(Button b)
    {
        if (testRecorder != null && testRecorder.isRecording()) return;
        if (!requireAsrModel()) return;
        if (android.os.Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
        {
            pendingVoiceTest = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            toast("请先允许麦克风权限，再按住说话");
            return;
        }
        VoiceRecorder r = new VoiceRecorder();
        if (!r.start(() -> ui.post(() -> stopVoiceTestAndShow(b))))
        {
            toast("无法开始录音（检查麦克风权限或是否被占用）");
            return;
        }
        testRecorder = r;
        b.setText("录音中…松开识别");
    }

    /** 松开：结束录音 → 本地识别 → 模态框显示结果 */
    private void stopVoiceTestAndShow(Button b)
    {
        VoiceRecorder r = testRecorder;
        testRecorder = null;
        final String idle = "语音转文字测试（按住说话）";
        if (r == null)
        {
            b.setText(idle);
            return;
        }
        byte[] wav = r.stop();
        if (wav == null || wav.length < 2000)
        {
            b.setText(idle);
            toast("没录到声音");
            return;
        }
        b.setText("识别中…");
        new Thread(() ->
        {
            try
            {
                if (!LocalAsr.isReady()) ui.post(() -> b.setText("首次加载模型…"));
                LocalAsr.init(MainActivity.this);
                String text = LocalAsr.recognizeWav(wav);
                ui.post(() ->
                {
                    b.setText(idle);
                    showVoiceTestResult(text);
                });
            }
            catch (Exception e)
            {
                final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                ui.post(() ->
                {
                    b.setText(idle);
                    toast("识别失败：" + msg);
                });
            }
        }, "asr-voicetest").start();
    }

    private void showVoiceTestResult(String text)
    {
        String out = text == null ? "" : text.trim();
        if (out.isEmpty()) out = "（没有识别到内容）";
        TextView view = new TextView(this);
        view.setText(out);
        view.setTextColor(C_TEXT);
        view.setTextSize(18);
        view.setPadding(dp(24), dp(16), dp(24), dp(16));
        view.setTextIsSelectable(true);
        NiceDialog.create(this)
            .title("语音转文字结果")
            .content(view)
            .positive("关闭", null)
            .show();
    }

    private void cancelVoiceTest()
    {
        if (testRecorder != null)
        {
            testRecorder.cancel();
            testRecorder = null;
        }
    }

    /** 收起输入法（游戏聊天框改用注入填字，不需要软键盘） */
    private void hideImeNow()
    {
        try
        {
            android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm == null) return;
            View v = getCurrentFocus();
            if (v != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            for (GameTab t : tabs.values())
            {
                if (t.webView != null) imm.hideSoftInputFromWindow(t.webView.getWindowToken(), 0);
            }
        }
        catch (Exception ignored) {}
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults)
    {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_RECORD_AUDIO) return;
        boolean granted = grantResults.length > 0
            && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted && voicePendingStart)
        {
            voicePendingStart = false;
            startVoiceRecording();
        }
        else if (granted && pendingMicStart)
        {
            pendingMicStart = false;
            toast("麦克风已授权，请再按住说话");
        }
        else if (granted && pendingVoiceTest)
        {
            pendingVoiceTest = false;
            toast("麦克风已授权，请再按住说话");
        }
        else if (!granted)
        {
            voicePendingStart = false;
            pendingVoiceTest = false;
            pendingMicStart = false;
            toast("没有麦克风权限，无法语音输入");
        }
    }

    private void showLauncher()
    {
        cancelVoice();
        cancelVoiceTest();
        cancelMicRecording();
        stopMove();
        battleMode = false;
        for (GameTab t : tabs.values())
        {
            t.webView.setVisibility(View.GONE);
            t.onPause();
        }
        if (battleLayer != null) battleLayer.setVisibility(View.GONE);
        hideBootOverlay();
        uiEditing = false;
        if (settingsDialog != null)
        {
            try { settingsDialog.dismiss(); } catch (Exception ignored) {}
        }
        if (bossPanel != null)
        {
            bossPanel.onHidden();
            bossPanel = null;
        }
        settingsDialog = null;
        buildLauncher();
        updatePipState();
    }

    private void openTab(AccountStore.Account account)
    {
        if (launcher != null && launcher.getParent() instanceof ViewGroup)
        {
            ((ViewGroup) launcher.getParent()).removeView(launcher);
            launcher = null;
        }
        GameTab tab = tabs.get(account.id);
        boolean isNew = (tab == null);
        if (tab == null)
        {
            buildGameViews();
            tab = new GameTab(this, this, account);
            tabs.put(account.id, tab);
            // buildGameViews() 里的 refreshRails() 发生在 tabs.put 之前，
            // 新标签不在那次刷新里；标记脏，保证 activateTab 一定重建左栏。
            railsDirty = true;
            gameArea.addView(tab.webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            tab.webView.setVisibility(View.GONE);
            tab.setVolume(0f);
            tab.setBlockGameIme(true);
            tab.start();
            // 有在线账号就挂前台保活：锁屏/切后台时进程不被冻结，心跳继续
            KeepAliveService.start(this);
        }
        else if (tab.webView.getParent() == null)
        {
            buildGameViews();
        }
        activateTab(account.id, false);
        updatePipState();
        if (isNew)
        {
            showBootOverlay();
            startBootWatch(tab);
        }
    }

    private void activateTab(String id, boolean fromTurn)
    {
        GameTab target = tabs.get(id);
        if (target == null) return;
        boolean wasActive = id.equals(activeTabId);
        if (bootTabId != null && !bootTabId.equals(id)) hideBootOverlay();
        // 当前若在工作台，先切回游戏视图（回合切换时也会走到这里）
        if (gameArea == null) buildGameViews();
        boolean resumedNow = false;
        for (Map.Entry<String, GameTab> e : tabs.entrySet())
        {
            boolean on = e.getKey().equals(id);
            GameTab gt = e.getValue();
            gt.webView.setVisibility(on ? View.VISIBLE : View.GONE);
            if (on)
            {
                // 已是前台就不重复 resume：回合信号会频繁重复激活同一标签，
                // 重复 resume 会反复重置 rAF / 重放音频，造成抖动
                if (!gt.isForeground())
                {
                    gt.onResume();
                    resumedNow = true;
                }
            }
            else if (gt.isForeground())
            {
                gt.onPause();
            }
        }
        activeTabId = id;
        // 只有真正发生了可见性切换才重设 fit，避免回合信号堆积 evaluateJavascript
        if (!wasActive || resumedNow) target.setFitMode("contain");
        for (Map.Entry<String, GameTab> e : tabs.entrySet())
        {
            GameTab gt = e.getValue();
            gt.setVolume(e.getKey().equals(id) && !gt.muted ? 1f : 0f);
        }
        styleTurnButton(rightTurnButton, target.turnAction);
        updateBossRailButton();
        target.setBattleMode(battleMode);
        // 同一标签重复激活（如每次回合信号）不重建左栏，避免打断长按/拖动；
        // 但标签集合刚变化过（railsDirty）时必须重建，否则新标签的卡片不会出现。
        if (!wasActive || railsDirty)
        {
            railsDirty = false;
            refreshRails();
        }
    }

    private void closeTab(String id)
    {
        if (id.equals(voiceTabId)) cancelVoice();
        if (id.equals(activeTabId)) stopMove();
        GameTab t = tabs.remove(id);
        if (t != null)
        {
            if (gameArea != null) gameArea.removeView(t.webView);
            t.destroy();
        }
        updatePipState();
        if (tabs.isEmpty())
        {
            // 关闭最后一个账号标签：自动回工作台。
            // activeTabId 必须清空：否则立刻重新打开同一个账号时 activateTab 会
            // 认为「已经在激活状态」而跳过 refreshRails，新卡片就不出现在左栏。
            activeTabId = null;
            railsDirty = false;
            KeepAliveService.stop(this);
            showLauncher();
            return;
        }
        if (id.equals(activeTabId))
        {
            activeTabId = tabs.keySet().iterator().next();
        }
        refreshRails();
    }

    /** 左侧账号卡片 + 右侧状态刷新 */
    private void refreshRails()
    {
        if (leftAccountList == null) return;
        updateBossRailButton();
        leftAccountList.removeAllViews();

        for (Map.Entry<String, GameTab> e : tabs.entrySet())
        {
            final String id = e.getKey();
            GameTab t = e.getValue();
            boolean active = id.equals(activeTabId);

            Button card = new Button(this);
            String label = (t.account.note == null || t.account.note.isEmpty())
                ? t.account.user : t.account.note;
            if (label.length() > 4) label = label.substring(0, 4);
            String action = t.turnAction == null ? "switch" : t.turnAction;
            String mark = "pass".equals(action) ? "·P" : ("dig".equals(action) ? "·埋" : "");
            card.setText(label + mark);
            card.setTextSize(11);
            card.setAllCaps(false);
            // 当前标签保持行为色高亮；后台标签统一用灰色，不做降亮处理
            card.setBackgroundColor(active ? behaviorColor(action) : 0xFF3A3F47);
            card.setTextColor(active ? Color.WHITE : 0xFFD6DBE2);
            card.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            addRipple(card);
            card.setPadding(dp(1), dp(10), dp(1), dp(10));
            card.setCompoundDrawablePadding(dp(2));
            int icon = getResources().getIdentifier(
                t.muted ? "ic_volume_off" : "ic_volume_on", "drawable", getPackageName());
            card.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(6), 0, 0);
            card.setLayoutParams(lp);
            installCardTouch(card, id, leftAccountList);
            leftAccountList.addView(card);
        }
    }

    /** 账号卡片：点击切换；长按不放弹出菜单（关闭），长按后拖动可排序 */
    private void installCardTouch(final Button card, final String id, final LinearLayout list)
    {
        final float[] downY = {0};
        final boolean[] longPressed = {false};
        final boolean[] dragging = {false};
        final int[] lastTarget = {-1};
        final Runnable timer = () ->
        {
            longPressed[0] = true;
            card.setAlpha(0.9f);
            try { card.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); }
            catch (Exception ignored) {}
        };

        card.setOnTouchListener((v, ev) ->
        {
            switch (ev.getActionMasked())
            {
                case MotionEvent.ACTION_DOWN:
                    downY[0] = ev.getRawY();
                    longPressed[0] = false;
                    dragging[0] = false;
                    lastTarget[0] = -1;
                    card.setTranslationY(0);
                    card.setAlpha(1f);
                    for (int i = 0; i < list.getChildCount(); i++)
                    {
                        View c = list.getChildAt(i);
                        c.animate().cancel();
                        c.setTranslationY(0);
                    }
                    v.postDelayed(timer, 420);
                    return true;

                case MotionEvent.ACTION_MOVE:
                {
                    float dy = ev.getRawY() - downY[0];
                    if (!longPressed[0])
                    {
                        if (Math.abs(dy) > dp(12)) v.removeCallbacks(timer);
                        return true;
                    }
                    if (Math.abs(dy) > dp(8)) dragging[0] = true;
                    if (dragging[0])
                    {
                        v.setTranslationY(dy);
                        int from = list.indexOfChild(card);
                        int target = dragTargetIndex(list, card);
                        if (target != lastTarget[0])
                        {
                            lastTarget[0] = target;
                            applyDragOffsets(list, card, from, target);
                        }
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP:
                {
                    v.removeCallbacks(timer);
                    boolean wasLong = longPressed[0];
                    boolean wasDrag = dragging[0];
                    card.setTranslationY(0);
                    card.setAlpha(1f);
                    if (wasLong && wasDrag)
                    {
                        int target = dragTargetIndex(list, card);
                        moveTabTo(id, target);
                    }
                    else if (wasLong)
                    {
                        showTabMenu(id);
                    }
                    else if (Math.abs(ev.getRawY() - downY[0]) < dp(12))
                    {
                        // 点左侧喇叭图标 = 切换静音，其它位置 = 切标签
                        if (ev.getX() <= dp(22)) toggleMute(id);
                        else activateTab(id, false);
                    }
                    else
                    {
                        resetDragOffsets(list);
                    }
                    return true;
                }

                case MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(timer);
                    card.setTranslationY(0);
                    card.setAlpha(1f);
                    resetDragOffsets(list);
                    return true;

                default:
                    return true;
            }
        });
    }

    /** 拖动时其它卡片让位：向上/向下留出被拖动卡片的空间（带动画） */
    private void applyDragOffsets(LinearLayout list, View dragged, int from, int target)
    {
        int pitch = dragged.getHeight() + dp(6);
        int n = list.getChildCount();
        for (int i = 0; i < n; i++)
        {
            View c = list.getChildAt(i);
            if (c == dragged) continue;
            float shift = 0f;
            if (from < target && i > from && i <= target) shift = -pitch;
            else if (from > target && i >= target && i < from) shift = pitch;
            if (Math.abs(c.getTranslationY() - shift) > 1f)
            {
                c.animate().translationY(shift).setDuration(150).start();
            }
        }
    }

    private void resetDragOffsets(LinearLayout list)
    {
        for (int i = 0; i < list.getChildCount(); i++)
        {
            list.getChildAt(i).animate().translationY(0).setDuration(140).start();
        }
    }

    /** 切换某个标签的静音状态（持久化到账号） */
    private void toggleMute(String id)
    {
        GameTab t = tabs.get(id);
        if (t == null) return;
        t.muted = !t.muted;
        t.account.muted = t.muted;
        store.upsert(t.account);
        if (id.equals(activeTabId)) t.setVolume(t.muted ? 0f : 1f);
        refreshRails();
        String label = (t.account.note == null || t.account.note.isEmpty())
            ? t.account.user : t.account.note;
        toast((t.muted ? "已静音：" : "已取消静音：") + label);
    }

    /** 拖动中的卡片中心在当前列表里的插入位置（排除自己） */
    private int dragTargetIndex(LinearLayout list, View card)
    {
        int n = list.getChildCount();
        int dragCenter = card.getTop() + card.getHeight() / 2 + Math.round(card.getTranslationY());
        int target = 0;
        for (int i = 0; i < n; i++)
        {
            View c = list.getChildAt(i);
            if (c == card) continue;
            int center = c.getTop() + c.getHeight() / 2;
            if (dragCenter > center) target++;
        }
        return target;
    }

    /** 持久化顺序（内存内重排 LinkedHashMap，左栏立即刷新） */
    private void moveTabTo(String id, int target)
    {
        List<String> order = new ArrayList<>(tabs.keySet());
        int from = order.indexOf(id);
        if (from < 0) return;
        if (target < 0) target = 0;
        if (target > order.size() - 1) target = order.size() - 1;
        if (from == target)
        {
            refreshRails();
            return;
        }
        order.remove(from);
        order.add(target, id);

        Map<String, GameTab> copy = new LinkedHashMap<>();
        for (String key : order) copy.put(key, tabs.get(key));
        tabs.clear();
        tabs.putAll(copy);
        refreshRails();
    }

    private void showTabMenu(String id)
    {
        GameTab t = tabs.get(id);
        if (t == null) return;
        String label = (t.account.note == null || t.account.note.isEmpty())
            ? t.account.user : t.account.note;
        NiceDialog.create(this)
            .title("关闭标签页")
            .message("是否关闭标签页？\n\n" + label)
            .positive("确认", () -> closeTab(id))
            .negative("取消", null)
            .show();
    }

    // ------------------------------------------------------------ Host 回调

    @Override
    public int gatewayPort()
    {
        return gateway == null ? 0 : gateway.port();
    }

    /** 1+2 自埋：方向键 + 1 + 2（间隔 50ms），再按空格 40ms 后抬起；左右轮流 */
    private void dispatchDig(final GameTab tab)
    {
        final boolean right = tab.digRightNext;
        tab.digRightNext = !right;
        final String arrow = right ? "ArrowRight" : "ArrowLeft";
        log("turn", "dig " + (right ? "Right" : "Left") + " -> " + tab.account.user);
        final int[] step = {0};
        Runnable r = new Runnable()
        {
            @Override
            public void run()
            {
                switch (step[0])
                {
                    case 0:
                        tab.fireArrowDown(arrow);
                        tab.fireArrowUp(arrow);
                        break;
                    case 1:
                        tab.fireDigit('1');
                        break;
                    case 2:
                        tab.fireDigit('2');
                        break;
                    case 3:
                        // 空格按住 40ms 再抬起
                        tab.fireKeyDown("Space");
                        ui.postDelayed(() -> tab.fireKeyUp("Space"), 40);
                        return;
                    default:
                        return;
                }
                step[0]++;
                ui.postDelayed(this, 50);
            }
        };
        ui.post(r);
    }

    /** 行为对应的代表色（与右栏按钮一致） */
    private int behaviorColor(String action)
    {
        if ("pass".equals(action)) return 0xFF2E7D32;
        if ("dig".equals(action)) return 0xFFC0392B;
        return 0xFF2A6FD6;
    }

    @Override
    public void onTabTurn(GameTab tab, boolean freshTurn)
    {
        log("turn", "signal from " + tab.account.user + " autoPass=" + tab.autoPass
            + " autoSwitch=" + store.autoSwitchOnTurn() + " fresh=" + freshTurn);
        ui.post(() ->
        {
            if (freshTurn) tab.autoExpandDone = false;
            if ("pass".equals(tab.turnAction))
            {
                // 静默发送 P，不打扰；1.2s 内重复的回合信号只发一次
                long now = System.currentTimeMillis();
                if (now - tab.lastPassAt < 1200) return;
                tab.lastPassAt = now;
                tab.dispatchPass();
                return;
            }
            if ("dig".equals(tab.turnAction))
            {
                // 1+2 自埋：左/右方向键 + 1 + 2 + 空格，间隔 50ms，左右轮流
                long now = System.currentTimeMillis();
                if (now - tab.lastPassAt < 1200) return;
                tab.lastPassAt = now;
                dispatchDig(tab);
                return;
            }
            activateTab(tab.account.id, true);
            // 回合开始：右侧栏切换成战斗仪表盘（已在该模式则不重建，避免打断长按）
            if (!battleMode) buildBattleRail();
            // 自动展开快捷出招列表：一回合只展开一次，出手后不再重复展开
            if (store.autoExpandMoves())
            {
                if (!movesOpen && !tab.autoExpandDone)
                {
                    movesOpen = true;
                    tab.autoExpandDone = true;
                    buildBattleRail();
                }
                else
                {
                    tab.autoExpandDone = true;
                }
            }
            log("ui", "turn->battle rail active=" + activeTabId + " rail=" + (rightRail != null)
                + " children=" + (rightRail == null ? -1 : rightRail.getChildCount())
                + " battleMode=" + battleMode);
        });
    }

    @Override
    public void log(String tag, String msg)
    {
        android.util.Log.i(TAG, "[" + tag + "] " + msg);
    }

    // ------------------------------------------------------------ 蓝牙拍照遥控器

    private static final int[] REMOTE_KEYS = {
        android.view.KeyEvent.KEYCODE_VOLUME_UP,
        android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
        android.view.KeyEvent.KEYCODE_ENTER,
        android.view.KeyEvent.KEYCODE_SPACE,
        android.view.KeyEvent.KEYCODE_HEADSETHOOK,
        android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        android.view.KeyEvent.KEYCODE_CAMERA,
        android.view.KeyEvent.KEYCODE_FOCUS
    };

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event)
    {
        int code = event.getKeyCode();
        if (!isRemoteKey(code)) return super.dispatchKeyEvent(event);

        boolean down = event.getAction() == android.view.KeyEvent.ACTION_DOWN;
        boolean up = event.getAction() == android.view.KeyEvent.ACTION_UP;
        if (down) store.setLastRemoteKeyCode(code);

        // 测试模态框打开时：只显示状态，不派发到游戏
        boolean testShowing = remoteTestActive && remoteTestDialog != null
            && remoteTestDialog.isShowing();
        if (remoteTestActive && !testShowing)
        {
            // 状态兜底：对话框已关但标记未清，避免实战按键被误吞
            remoteTestActive = false;
            remoteTestStatus = null;
            remoteKeyHeld = false;
        }
        if (testShowing)
        {
            if (down)
            {
                if (!remoteKeyHeld)
                {
                    remoteKeyHeld = true;
                    if (remoteTestStatus != null) remoteTestStatus.setText("蓄力中…");
                }
                return true;
            }
            if (up)
            {
                remoteKeyHeld = false;
                if (remoteTestStatus != null) remoteTestStatus.setText("发射！");
                return true;
            }
            return true;
        }

        if (!store.remoteEnabled() || tabs.isEmpty())
        {
            if (up) remoteKeyHeld = false;
            return super.dispatchKeyEvent(event);
        }

        // 实战：按住 = 空格按下（蓄力），松开 = 空格抬起（发射）
        if (down)
        {
            if (!remoteKeyHeld)
            {
                remoteKeyHeld = true;
                triggerRemote(true);
            }
            return true; // 吞掉，避免音量键调音量
        }
        if (up)
        {
            if (remoteKeyHeld)
            {
                remoteKeyHeld = false;
                triggerRemote(false);
            }
            return true;
        }
        return true;
    }

    /** 蓝牙快门：down=按住空格蓄力，up=松开空格发射 */
    private void triggerRemote(boolean down)
    {
        GameTab tab = activeTabId == null ? null : tabs.get(activeTabId);
        if (tab == null && !tabs.isEmpty()) tab = tabs.values().iterator().next();
        if (tab == null) return;
        if (down) tab.fireKeyDown("Space");
        else tab.fireKeyUp("Space");
        log("fire", "remote " + (down ? "down(charge)" : "up(fire)") + " -> " + tab.account.user);
    }

    /** 触发一次「开炮」：按键模式或点击模式 */
    private void triggerFire(String from)
    {
        GameTab tab = activeTabId == null ? null : tabs.get(activeTabId);
        if (tab == null && !tabs.isEmpty()) tab = tabs.values().iterator().next();
        if (tab == null)
        {
            toast("没有打开的标签");
            return;
        }
        if ("tap".equals(store.remoteMode()))
        {
            tab.fireTap(store.fireX(), store.fireY());
            toast("开炮（点击 " + store.fireX() + "," + store.fireY() + "）");
        }
        else
        {
            tab.fireKey(store.remoteKey());
            toast("开炮（按键 " + store.remoteKey() + "）");
        }
        log("fire", from + " -> " + tab.account.user);
    }

    public void onFirePointPicked(int x, int y)
    {
        store.setFirePoint(x, y);
        toast("开炮位置已设为 (" + x + "," + y + ")");
    }

    // ------------------------------------------------------------ 杂项

    private int dp(int v)
    {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    /** 任何情况都不弹通知：只写日志，避免遮挡游戏操作 */
    private void toast(String s)
    {
        android.util.Log.i(TAG, "[ui] " + s);
    }

    public String browserUserAgent()
    {
        return "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36";
    }

    public void uiLog(String tag, String msg)
    {
        android.util.Log.i(TAG, "[" + tag + "] " + msg);
    }

    // ------------------------------------------------------------ 初始化 loading

    private void showBootOverlay()
    {
        if (gameArea == null) return;
        if (bootOverlay == null || bootOverlay.getParent() != gameArea)
        {
            FrameLayout box = new FrameLayout(this);
            box.setBackgroundColor(0xFF0B0F14);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);

            android.widget.ProgressBar pb = new android.widget.ProgressBar(this);
            pb.setIndeterminate(true);
            try
            {
                pb.setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(0xFF66BB6A));
            }
            catch (Exception ignored) {}
            col.addView(pb, new LinearLayout.LayoutParams(dp(42), dp(42)));

            TextView tv = new TextView(this);
            tv.setText("正在初始化游戏框架…");
            tv.setTextColor(0xFFB8C6DA);
            tv.setTextSize(13);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(14), 0, 0);
            col.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            box.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
            gameArea.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            bootOverlay = box;
        }
        bootOverlay.setVisibility(View.VISIBLE);
        bootOverlay.bringToFront();
    }

    private void startBootWatch(final GameTab tab)
    {
        stopBootWatch();
        if (tab == null) return;
        bootTabId = tab.account.id;
        final long started = android.os.SystemClock.uptimeMillis();
        bootPoll = new Runnable()
        {
            @Override
            public void run()
            {
                GameTab t = bootTabId == null ? null : tabs.get(bootTabId);
                if (t == null || !bootTabId.equals(activeTabId)
                    || android.os.SystemClock.uptimeMillis() - started > 20000)
                {
                    hideBootOverlay();
                    return;
                }
                t.checkRuffleReady(ok ->
                {
                    if (ok && bootTabId != null && bootTabId.equals(activeTabId))
                    {
                        log("boot", "ruffle ready " + bootTabId);
                        hideBootOverlay();
                    }
                    else if (bootPoll != null)
                    {
                        ui.postDelayed(bootPoll, 150);
                    }
                });
            }
        };
        ui.postDelayed(bootPoll, 200);
    }

    private void stopBootWatch()
    {
        if (bootPoll != null)
        {
            ui.removeCallbacks(bootPoll);
            bootPoll = null;
        }
        bootTabId = null;
    }

    private void hideBootOverlay()
    {
        stopBootWatch();
        if (bootOverlay != null) bootOverlay.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------ 后台保活（PiP / 省电）

    private boolean pipActive;

    @Override
    protected void onResume()
    {
        super.onResume();
        updatePipState();
        // 有在线标签就确保保活服务在跑（万一被系统回收后自愈）
        if (!tabs.isEmpty()) KeepAliveService.start(this);
        // 从后台/PiP 回到前台：明确恢复当前标签的渲染循环。
        // 停在工作台时不要恢复（标签仍是隐藏的，恢复会空跑），等用户点进标签再走 activateTab。
        GameTab active = launcher == null && activeTabId != null ? tabs.get(activeTabId) : null;
        if (active != null)
        {
            active.resumeNow();
            ui.postDelayed(active::resumeNow, 600);
        }
    }

    /** Android 11 及以下：按 Home 时手动进入悬浮小窗（12+ 用 autoEnter） */
    @Override
    protected void onUserLeaveHint()
    {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT < 31) tryEnterPip();
    }

    /** 有游戏标签且开启悬浮窗时，允许系统在退到后台时自动缩小；没有标签则关闭 */
    private void updatePipState()
    {
        if (Build.VERSION.SDK_INT < 26) return;
        try
        {
            boolean want = store != null && store.pipEnabled() && !tabs.isEmpty()
                && launcher == null
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
            if (Build.VERSION.SDK_INT >= 31)
            {
                PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
                b.setAspectRatio(pipAspect());
                b.setAutoEnterEnabled(want);
                setPictureInPictureParams(b.build());
            }
        }
        catch (Exception e)
        {
            log("pip", "update fail " + e);
        }
    }

    /** 悬浮小窗比例 = 当前游戏画面（WebView）的宽高比，按比例缩放而不是裁切 */
    private Rational pipAspect()
    {
        int w = 0, h = 0;
        GameTab t = activeTabId == null ? null : tabs.get(activeTabId);
        if (t != null && t.webView != null)
        {
            w = t.webView.getWidth();
            h = t.webView.getHeight();
        }
        if (w <= 0 || h <= 0)
        {
            w = 1000;
            h = 600;
        }
        double r = (double) w / h;
        if (r < 0.42 || r > 2.39)
        {
            w = 5;
            h = 3;
        }
        int g = gcd(Math.max(1, w), Math.max(1, h));
        return new Rational(w / g, h / g);
    }

    private static int gcd(int a, int b)
    {
        while (b != 0)
        {
            int t = a % b;
            a = b;
            b = t;
        }
        return Math.max(1, a);
    }

    private void tryEnterPip()
    {
        if (Build.VERSION.SDK_INT < 26) return;
        if (pipActive || isFinishing()) return;
        if (store == null || !store.pipEnabled() || tabs.isEmpty()) return;
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
        try
        {
            PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
            b.setAspectRatio(pipAspect());
            enterPictureInPictureMode(b.build());
            log("pip", "enter");
        }
        catch (Exception e)
        {
            log("pip", "enter fail " + e);
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration config)
    {
        super.onPictureInPictureModeChanged(inPip, config);
        pipActive = inPip;
        log("pip", inPip ? "on" : "off");
        // 小窗/锁屏期间确保保活服务在跑（幂等）
        if (inPip) KeepAliveService.start(this);
        applyPipLayout(inPip);
        // PiP 进出会冻结/恢复 WebView 的 rAF，必须显式重启，否则回到全屏后卡屏
        GameTab active = activeTabId == null ? null : tabs.get(activeTabId);
        if (active != null)
        {
            ui.postDelayed(active::resumeNow, inPip ? 150 : 100);
            ui.postDelayed(active::resumeNow, inPip ? 900 : 800);
        }
    }

    /** 悬浮小窗里只保留游戏画面：隐藏两侧栏和方向键；退出后恢复 */
    private void applyPipLayout(boolean pip)
    {
        if (leftRail != null) leftRail.setVisibility(pip ? View.GONE : View.VISIBLE);
        if (rightRail != null) rightRail.setVisibility(pip ? View.GONE : View.VISIBLE);
        if (battleLayer != null)
            battleLayer.setVisibility((!pip && battleMode) ? View.VISIBLE : View.GONE);
        if (pip)
        {
            setArrowsVisible(false);
        }
        else
        {
            setArrowsVisible(battleMode);
            updateLeftArrows();
        }
        if (pip)
        {
            if (store.pipMute())
            {
                for (GameTab t : tabs.values()) t.setVolume(0f);
            }
        }
        else
        {
            for (Map.Entry<String, GameTab> e : tabs.entrySet())
            {
                GameTab gt = e.getValue();
                gt.setVolume(e.getKey().equals(activeTabId) && !gt.muted ? 1f : 0f);
            }
        }
        for (GameTab t : tabs.values())
        {
            t.setFitMode("contain");
            // PiP 切换后 WebView 视口要过一两帧才稳定，多次强制重算，确保是缩放而非裁切
            ui.postDelayed(t::refitNow, 80);
            ui.postDelayed(t::refitNow, 350);
            ui.postDelayed(t::refitNow, 900);
        }
    }

    /** 小窗时只留游戏画面：工具栏重建后也要重新把两侧栏压下去 */
    private void applyPipChrome()
    {
        if (leftRail != null) leftRail.setVisibility(pipActive ? View.GONE : View.VISIBLE);
        if (rightRail != null) rightRail.setVisibility(pipActive ? View.GONE : View.VISIBLE);
        if (pipActive && battleLayer != null) battleLayer.setVisibility(View.GONE);
    }

    /** 首次启动提示把省电策略设为「无限制」，否则后台容易被系统冻结断线 */
    private void maybeShowBatteryGuide()
    {
        maybeShowBatteryGuide(false);
    }

    private void maybeShowBatteryGuide(boolean force)
    {
        if (isFinishing()) return;
        boolean ignoring = isIgnoringBatteryOptimizations();
        log("battery", "guide shown=" + store.batteryGuideShown()
            + " ignoring=" + ignoring + " force=" + force);
        if (!force && store.batteryGuideShown()) return;
        if (!force && ignoring)
        {
            store.setBatteryGuideShown(true);
            return;
        }
        store.setBatteryGuideShown(true);
        NiceDialog.create(this)
            .title("防止切后台断线")
            .message("游戏切到后台后，系统可能冻结网络导致断线。\n\n"
                + "建议：\n"
                + "1. 把本应用的省电策略设为「无限制」；\n"
                + "2. 允许后台运行 / 自启动；\n"
                + "3. 按 Home 键时会自动缩成悬浮小窗继续运行（可在 设置 → 战斗设置 关闭）。")
            .positive("去设置", this::openBatterySettings)
            .negative("以后再说", null)
            .show();
    }

    private boolean isIgnoringBatteryOptimizations()
    {
        try
        {
            android.os.PowerManager pm =
                (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        }
        catch (Exception e)
        {
            return false;
        }
    }

    private void openBatterySettings()
    {
        try
        {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName())));
            log("battery", "request ignore optimizations");
            return;
        }
        catch (Exception ignored) {}
        try
        {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
        catch (Exception e)
        {
            toast("无法打开省电设置：" + e);
        }
    }

    @Override
    protected void onDestroy()
    {
        cancelVoice();
        cancelVoiceTest();
        cancelMicRecording();
        try { if (simReceiver != null) unregisterReceiver(simReceiver); } catch (Exception ignored) {}
        for (GameTab t : new ArrayList<>(tabs.values())) t.destroy();
        KeepAliveService.stop(this);
        if (gateway != null) gateway.shutdown();
        super.onDestroy();
    }
}
