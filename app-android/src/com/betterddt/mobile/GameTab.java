package com.betterddt.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一个账号 = 一个标签页 = 一个 WebView + 一个 Ruffle 实例。
 * 回合检测沿用桌面版原理：游戏会在轮到你出手时把 document.title 改成「轮到你出手了」，
 * 这里同时监听 WebChromeClient.onReceivedTitle 与页面内轮询，双保险。
 */
public class GameTab
{
    /** 禁用全屏输入法（extract UI）：手动打字时用普通小键盘 */
    @SuppressLint("ViewConstructor")
    private static class GameWebView extends WebView
    {
        GameWebView(Context ctx)
        {
            super(ctx);
        }

        @Override
        public InputConnection onCreateInputConnection(EditorInfo outAttrs)
        {
            InputConnection ic = super.onCreateInputConnection(outAttrs);
            if (outAttrs != null)
            {
                outAttrs.imeOptions |= EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    | EditorInfo.IME_FLAG_NO_FULLSCREEN;
            }
            return ic;
        }
    }

    public interface Host
    {
        int gatewayPort();

        void onTabTurn(GameTab tab);

        void log(String tag, String msg);
    }

    public final AccountStore.Account account;
    public final WebView webView;
    public volatile boolean autoPass;
    public volatile boolean muted;
    public volatile String turnAction = "switch";
    public volatile long lastTurnAt = 0;
    public volatile long lastPassAt = 0;
    /** 1+2 自埋：下一次先发左还是右（false=左） */
    public volatile boolean digRightNext = false;
    public volatile String lastTitle = "";
    private volatile String fitMode = "contain";
    private volatile boolean blockIme = true;
    public volatile int[] pickedPoint;

    private final Host host;
    private final Context ctx;
    private boolean turnLatched;
    private volatile boolean loaded;

    @SuppressLint("SetJavaScriptEnabled")
    public GameTab(Context ctx, Host host, AccountStore.Account account)
    {
        this.ctx = ctx;
        this.host = host;
        this.account = account;
        this.autoPass = account.autoPass;
        this.muted = account.muted;
        this.turnAction = (account.turnAction == null || account.turnAction.isEmpty())
            ? (account.autoPass ? "pass" : "switch") : account.turnAction;

        webView = new GameWebView(ctx);
        webView.setBackgroundColor(0xFF101318);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setTextZoom(100);

        webView.addJavascriptInterface(new Bridge(), "DDTNative");

        webView.setWebViewClient(new WebViewClient()
        {
            @Override
            public void onPageFinished(WebView view, String url)
            {
                applyImeBlock();
                setFitMode(fitMode);
            }
        });
        webView.setWebChromeClient(new WebChromeClient()
        {
            @Override
            public void onReceivedTitle(WebView view, String title)
            {
                handleTitle(title);
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m)
            {
                host.log("js:" + account.user, m.message());
                return true;
            }
        });
    }

    public void start()
    {
        new Thread(() ->
        {
            try
            {
                host.log("login", "start " + account.user);
                Protocol.LoginResult r = Protocol.login(account.platform, account.user, account.pass, account.serverId);
                if (!r.ok || r.gameUrl.isEmpty())
                {
                    host.log("login", "fail " + account.user + ": " + r.message);
                    return;
                }
                String pageUrl = Protocol.resolveGameUrl(r.gameUrl);
                if (pageUrl == null)
                {
                    host.log("login", "resolve fail " + account.user);
                    return;
                }
                Matcher m = Pattern.compile("^(https?)://([^/]+)(/.*)?$").matcher(pageUrl);
                if (!m.find()) return;
                String gw = "http://127.0.0.1:" + host.gatewayPort() + "/p/" + m.group(1) + "/" + m.group(2)
                    + (m.group(3) == null || m.group(3).isEmpty() ? "/" : m.group(3));
                host.log("nav", account.user + " -> " + gw);
                webView.post(() ->
                {
                    webView.loadUrl(gw);
                    loaded = true;
                });
            }
            catch (Exception e)
            {
                host.log("login", "exception " + account.user + ": " + e);
            }
        }, "login-" + account.user).start();
    }

    /** 回合检测：命中关键词 → 上锁 → 通知宿主；标题复位后重新武装（同桌面版） */
    private void handleTitle(String title)
    {
        if (title == null) return;
        lastTitle = title;
        host.log("title:" + account.user, title);
        String t = title.trim();
        boolean turnTitle = t.contains("轮到你") || t.contains("出手了") || t.contains("手了") || t.equals("了");
        if (!turnTitle)
        {
            if (turnLatched) turnLatched = false;
            return;
        }
        if (turnLatched) return;
        turnLatched = true;
        lastTurnAt = System.currentTimeMillis();
        host.onTabTurn(this);
    }

    /** 自动托管：向本标签的 Ruffle 派发一次 P 键
     *  Ruffle 的 keydown 监听在 window 上，且需要实例焦点；
     *  旧实现把事件派发到 shadow DOM 的 canvas（composed=false，冒泡不到 window），已改为走 fireKey。 */
    public void dispatchPass()
    {
        fireKey("P");
    }

    /** 蓝牙遥控「按键模式」：给 Ruffle 派发一次按键
     *  Ruffle 的 keydown 监听挂在 window 上，且要求实例已获得焦点（focusin）；
     *  因此先 focus + 补发 focusin，再在 window 上派发 keydown/keypress/keyup。 */
    public void fireKey(String key)
    {
        String js = "(function(){try{var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';"
            + "if(!p.hasAttribute('tabindex'))p.setAttribute('tabindex','0');"
            + "try{p.focus();}catch(e){}"
            + "try{p.dispatchEvent(new FocusEvent('focusin',{bubbles:true}));}catch(e){}"
            + "var k='" + key + "',code={Space:'Space',Enter:'Enter',P:'KeyP'}[k]||'Space',"
            + "kc={Space:32,Enter:13,P:80}[k]||32,chr={Space:' ',Enter:'Enter',P:'p'}[k]||' ';"
            + "['keydown','keypress','keyup'].forEach(function(n){"
            + "window.dispatchEvent(new KeyboardEvent(n,{key:chr,code:code,keyCode:kc,which:kc,charCode:n==='keypress'?kc:0,bubbles:true,cancelable:true}));});"
            + "return 'ok';}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, v -> host.log("fire", account.user + " key=" + key + " -> " + v));
    }

    /** 蓝牙拍照键：按住 → 只发 keydown（空格持续按住=蓄力） */
    public void fireKeyDown(String key)
    {
        String js = keyEventJs(key, true);
        webView.evaluateJavascript(js, v -> host.log("fire", account.user + " keydown " + key + " -> " + v));
    }

    /** 蓝牙拍照键：松开 → 只发 keyup（松开发射） */
    public void fireKeyUp(String key)
    {
        String js = keyEventJs(key, false);
        webView.evaluateJavascript(js, v -> host.log("fire", account.user + " keyup " + key + " -> " + v));
    }

    /** 摇杆方向键：按下（保持按住状态） */
    public void fireArrowDown(String arrow)
    {
        webView.evaluateJavascript(keyEventJs(arrow, true),
            v -> host.log("move", account.user + " " + arrow + " down -> " + v));
    }

    /** 摇杆方向键：松开 */
    public void fireArrowUp(String arrow)
    {
        webView.evaluateJavascript(keyEventJs(arrow, false),
            v -> host.log("move", account.user + " " + arrow + " up -> " + v));
    }

    /** 单发 keydown/keyup（先补 Ruffle 实例焦点），按住时游戏能持续读到按键状态 */
    private static String keyEventJs(String key, boolean down)
    {
        return "(function(){try{var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';"
            + "if(!p.hasAttribute('tabindex'))p.setAttribute('tabindex','0');"
            + "try{p.focus();}catch(e){}"
            + "try{p.dispatchEvent(new FocusEvent('focusin',{bubbles:true}));}catch(e){}"
            + "var k='" + key + "',"
            + "code={Space:'Space',Enter:'Enter',P:'KeyP',ArrowLeft:'ArrowLeft',ArrowUp:'ArrowUp',"
            + "ArrowRight:'ArrowRight',ArrowDown:'ArrowDown'}[k]||'Space',"
            + "kc={Space:32,Enter:13,P:80,ArrowLeft:37,ArrowUp:38,ArrowRight:39,ArrowDown:40}[k]||32,"
            + "chr={Space:' ',Enter:'Enter',P:'p',ArrowLeft:'ArrowLeft',ArrowUp:'ArrowUp',"
            + "ArrowRight:'ArrowRight',ArrowDown:'ArrowDown'}[k]||' ';"
            + "window.dispatchEvent(new KeyboardEvent('" + (down ? "keydown" : "keyup") + "',"
            + "{key:chr,code:code,keyCode:kc,which:kc,bubbles:true,cancelable:true}));"
            + "return 'ok';}catch(e){return 'err '+e}})()";
    }

    /** 快捷出招：派发一个数字键（keydown + keypress + keyup） */
    public void fireDigit(char digit)
    {
        if (digit < '0' || digit > '9') return;
        int kc = 48 + (digit - '0');
        String js = "(function(){try{var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';"
            + "if(!p.hasAttribute('tabindex'))p.setAttribute('tabindex','0');"
            + "try{p.focus();}catch(e){}"
            + "try{p.dispatchEvent(new FocusEvent('focusin',{bubbles:true}));}catch(e){}"
            + "var ch='" + digit + "',code='Digit" + digit + "',kc=" + kc + ";"
            + "['keydown','keypress','keyup'].forEach(function(n){"
            + "window.dispatchEvent(new KeyboardEvent(n,{key:ch,code:code,keyCode:kc,which:kc,"
            + "charCode:n==='keypress'?kc:0,bubbles:true,cancelable:true}));});"
            + "return 'ok';}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, v -> host.log("move", account.user + " key " + digit + " -> " + v));
    }

    /** 单发字母键（keydown + keypress + keyup），用于必杀等热键 */
    public void fireLetter(char c)
    {
        final char key = Character.toLowerCase(c);
        if (key < 'a' || key > 'z') return;
        int kc = 'A' + (key - 'a');
        String code = "Key" + Character.toUpperCase(key);
        String js = "(function(){try{var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';"
            + "if(!p.hasAttribute('tabindex'))p.setAttribute('tabindex','0');"
            + "try{p.focus();}catch(e){}"
            + "try{p.dispatchEvent(new FocusEvent('focusin',{bubbles:true}));}catch(e){}"
            + "var ch='" + key + "',code='" + code + "',kc=" + kc + ";"
            + "['keydown','keypress','keyup'].forEach(function(n){"
            + "window.dispatchEvent(new KeyboardEvent(n,{key:ch,code:code,keyCode:kc,which:kc,"
            + "charCode:n==='keypress'?kc:0,bubbles:true,cancelable:true}));});"
            + "return 'ok';}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, v -> host.log("key", account.user + " press " + key + " -> " + v));
    }

    /** 蓝牙遥控「点击模式」：在 stage 坐标处派发一次点击 */
    public void fireTap(int x, int y)
    {
        String js = "(function(){try{var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';var cv=(p.shadowRoot&&p.shadowRoot.querySelector('canvas'))||p;"
            + "var r=cv.getBoundingClientRect();var sx=r.width/1000,sy=r.height/600;"
            + "var cx=r.left+" + x + "*sx,cy=r.top+" + y + "*sy;"
            + "function ev(n,b){cv.dispatchEvent(new PointerEvent(n,{pointerId:1,pointerType:'touch',isPrimary:true,"
            + "clientX:cx,clientY:cy,bubbles:true,cancelable:true,button:b||0,buttons:b===0?1:0}));}"
            + "ev('pointerdown');ev('pointerup');"
            + "cv.dispatchEvent(new MouseEvent('mousedown',{clientX:cx,clientY:cy,bubbles:true}));"
            + "cv.dispatchEvent(new MouseEvent('mouseup',{clientX:cx,clientY:cy,bubbles:true}));"
            + "return 'ok';}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, v -> host.log("fire", account.user + " tap(" + x + "," + y + ") -> " + v));
    }

    /** 自定义按钮：发送一次任意按键（单字符或 Space/Enter/F1 等特殊键） */
    public void fireCustomKey(String key)
    {
        if (key == null || key.isEmpty()) return;
        StringBuilder spec = new StringBuilder("{");
        String[][] named = {
            {"Space", " ", "Space", "32"},
            {"Enter", "Enter", "Enter", "13"},
            {"Tab", "Tab", "Tab", "9"},
            {"Escape", "Escape", "Escape", "27"},
            {"Esc", "Escape", "Escape", "27"},
            {"Backspace", "Backspace", "Backspace", "8"},
            {"Delete", "Delete", "Delete", "46"},
            {"Insert", "Insert", "Insert", "45"},
            {"Home", "Home", "Home", "36"},
            {"End", "End", "End", "35"},
            {"PageUp", "PageUp", "PageUp", "33"},
            {"PageDown", "PageDown", "PageDown", "34"},
            {"ArrowUp", "ArrowUp", "ArrowUp", "38"},
            {"ArrowDown", "ArrowDown", "ArrowDown", "40"},
            {"ArrowLeft", "ArrowLeft", "ArrowLeft", "37"},
            {"ArrowRight", "ArrowRight", "ArrowRight", "39"}
        };
        for (String[] n : named)
        {
            spec.append("'").append(n[0]).append("':['").append(n[1]).append("','")
                .append(n[2]).append("',").append(n[3]).append("],");
        }
        for (int i = 1; i <= 12; i++)
        {
            spec.append("'F").append(i).append("':['F").append(i).append("','F")
                .append(i).append("',").append(111 + i).append("],");
        }
        spec.append("}");
        String js = "(function(){try{var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';"
            + "if(!p.hasAttribute('tabindex'))p.setAttribute('tabindex','0');"
            + "try{p.focus();}catch(e){}"
            + "try{p.dispatchEvent(new FocusEvent('focusin',{bubbles:true}));}catch(e){}"
            + "var spec=" + spec + ",k=" + jsString(key) + ",key=null,code=null,kc=0;"
            + "if(spec[k]){key=spec[k][0];code=spec[k][1];kc=spec[k][2];}"
            + "else if(k.length===1){var u=k.toUpperCase();"
            + "if(/[A-Z]/.test(u)){key=k;code='Key'+u;kc=u.charCodeAt(0);}"
            + "else if(/[0-9]/.test(k)){key=k;code='Digit'+k;kc=k.charCodeAt(0);}"
            + "else{key=k;code='';kc=0;}}"
            + "else{key=k;code=k;kc=0;}"
            + "['keydown','keypress','keyup'].forEach(function(n){"
            + "window.dispatchEvent(new KeyboardEvent(n,{key:key,code:code,keyCode:kc,which:kc,"
            + "charCode:n==='keypress'?kc:0,bubbles:true,cancelable:true}));});"
            + "return 'ok '+key;}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, v -> host.log("fire", account.user + " customKey(" + key + ") -> " + v));
    }

    /** 语音输入：把文字逐个字符注入 Ruffle。
     *  Ruffle 的 keydown 监听挂在 window 上，`KeyboardEvent.key` 只有一个字符时
     *  会转成 TextInput 交给当前获得焦点的 Flash TextField —— 所以中文也能插入。
     *  前提：游戏里已经点过聊天输入框（Flash 内部焦点），这里只补 Ruffle 实例焦点。 */
    public void injectText(String text)
    {
        if (text == null || text.isEmpty()) return;
        String js = "(function(){try{var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';"
            + "if(!p.hasAttribute('tabindex'))p.setAttribute('tabindex','0');"
            + "try{p.focus();}catch(e){}"
            + "try{p.dispatchEvent(new FocusEvent('focusin',{bubbles:true}));}catch(e){}"
            + "var s=" + jsString(text) + ",n=0;"
            + "for(var i=0;i<s.length;){var cp=s.codePointAt(i);var ch=String.fromCodePoint(cp);"
            + "i+=ch.length;if(ch==='\\r'||ch==='\\n')continue;"
            + "window.dispatchEvent(new KeyboardEvent('keydown',{key:ch,code:'',keyCode:0,which:0,"
            + "bubbles:true,cancelable:true}));n++;}"
            + "return 'ok '+n;}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, v -> host.log("voice", account.user + " fill -> " + v));
    }

    /** 转成 JS 字符串字面量（处理引号/反斜杠/换行与 U+2028/U+2029） */
    private static String jsString(String s)
    {
        StringBuilder b = new StringBuilder(s.length() + 2);
        b.append('"');
        for (int i = 0; i < s.length(); i++)
        {
            char c = s.charAt(i);
            switch (c)
            {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20 || c == '\u2028' || c == '\u2029')
                        b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /** 校准：让用户点一下画面，回报 stage 坐标 */
    public void pickPoint()
    {
        String js = "(function(){try{if(window.__ddtPick)return 'busy';"
            + "window.__ddtPick=true;var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';var cv=(p.shadowRoot&&p.shadowRoot.querySelector('canvas'))||p;"
            + "cv.addEventListener('pointerdown',function h(e){"
            + "var r=cv.getBoundingClientRect();var sx=r.width/1000,sy=r.height/600;"
            + "var x=Math.round((e.clientX-r.left)/sx),y=Math.round((e.clientY-r.top)/sy);"
            + "cv.removeEventListener('pointerdown',h,true);window.__ddtPick=false;"
            + "try{DDTNative.onPick(x,y);}catch(err){}"
            + "},true);return 'picking';}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, v -> host.log("pick", account.user + " -> " + v));
    }

    /** 0=静音，1=正常；其余标签静音，只播当前标签 */
    public void setVolume(float v)
    {
        String js = "(function(){try{var p=document.querySelector('ruffle-player');"
            + "if(!p)return 'no-player';p.volume=" + v + ";return String(p.volume);"
            + "}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, null);
    }

    /** 屏蔽游戏输入法：开关只影响页面里 focus 隐藏输入框的行为，不碰 Flash 内部焦点 */
    public void setBlockGameIme(boolean on)
    {
        blockIme = on;
        applyImeBlock();
    }

    private void applyImeBlock()
    {
        final String js = "(function(){try{window.__ddtBlockIme=" + (blockIme ? "true" : "false") + ";"
            + "if(window.__ddtBlockIme){var p=document.querySelector('ruffle-player');"
            + "if(p&&p.shadowRoot){var i=p.shadowRoot.getElementById('virtual-keyboard');"
            + "if(i&&i===p.shadowRoot.activeElement){try{i.blur();}catch(e){}}}}"
            + "return 'ok';}catch(e){return 'err '+e}})()";
        webView.evaluateJavascript(js, null);
    }

    /** 立即按当前 WebView 视口重算缩放（PiP 尺寸变化后调用） */
    public void refitNow()
    {
        webView.evaluateJavascript(
            "window.__ddtFitNow?window.__ddtFitNow():'no-fit'",
            v -> host.log("fit", account.user + " " + v));
    }

    public void setFitMode(String mode)
    {
        fitMode = mode;
        final String js = "window.__ddtSetFit && window.__ddtSetFit('" + mode + "')";
        webView.evaluateJavascript(js, null);
        final long[] delays = {800, 2500, 6000};
        for (long d : delays)
        {
            webView.postDelayed(() -> webView.evaluateJavascript(js, null), d);
        }
    }

    public void onResume()
    {
        stopBackgroundTick();
        webView.onResume();
        webView.evaluateJavascript("window.__ddtNativeTick=false;window.__ddtAudioSet&&window.__ddtAudioSet(true)", null);
    }

    /** 非当前标签：冻结渲染/定时器，改用 Java 侧每 100ms 手动 tick，保持游戏逻辑同步 */
    public void onPause()
    {
        webView.onPause();
        webView.evaluateJavascript("window.__ddtNativeTick=true;window.__ddtAudioSet&&window.__ddtAudioSet(false)", null);
        startBackgroundTick();
    }

    // ------------------------------------------------------------ 后台低频 tick（多开同步）

    private final Handler bgHandler = new Handler(Looper.getMainLooper());
    private boolean bgTicking;
    private int bgOk;
    private int bgErr;

    private final Runnable bgTick = new Runnable()
    {
        @Override
        public void run()
        {
            if (!bgTicking) return;
            String js = "window.__ddtBgTick&&window.__ddtBgTick(" + SystemClock.uptimeMillis() + ")";
            webView.evaluateJavascript(js, v ->
            {
                if (v == null || v.contains("no-player") || v.contains("err"))
                {
                    bgErr++;
                    if (bgErr <= 3) host.log("perf", account.user + " bg tick fail: " + v);
                }
                else
                {
                    bgOk++;
                }
            });
            bgHandler.postDelayed(this, 100);
        }
    };

    private void startBackgroundTick()
    {
        if (bgTicking) return;
        bgTicking = true;
        bgHandler.postDelayed(bgTick, 100);
    }

    private void stopBackgroundTick()
    {
        bgTicking = false;
        bgHandler.removeCallbacks(bgTick);
    }

    /** 战斗仪表盘模式：页面里用来禁用“滑动=滚轮”的手势 */
    public void setBattleMode(boolean on)
    {
        webView.evaluateJavascript("window.__ddtBattleMode=" + (on ? "true" : "false"), null);
    }

    public void logRenderInfo()
    {
        webView.evaluateJavascript("window.__ddtRenderInfo&&window.__ddtRenderInfo()",
            v -> host.log("perf", account.user + " render " + v));
    }

    /** 查询 Flash 聊天输入框是否已聚焦（没有则先按 Enter 调起） */
    /** Ruffle 是否已启动完成（用于初始化 loading 遮罩） */
    public void checkRuffleReady(java.util.function.Consumer<Boolean> cb)
    {
        webView.evaluateJavascript(
            "window.__ddtRuffleReady&&window.__ddtRuffleReady()?'Y':'N'",
            v -> cb.accept(v != null && v.contains("Y")));
    }

    public void checkChatInputFocused(java.util.function.Consumer<Boolean> cb)
    {
        webView.evaluateJavascript(
            "window.__ddtChatInputActive&&window.__ddtChatInputActive()?'Y':'N'",
            v -> cb.accept(v != null && v.contains("Y")));
    }

    /** 调试：暂停本标签 2 秒并统计后台 tick 是否生效 */
    public void debugBackgroundTick(long ms)
    {
        bgOk = 0;
        bgErr = 0;
        webView.onPause();
        webView.evaluateJavascript("window.__ddtNativeTick=true;window.__ddtAudioSet&&window.__ddtAudioSet(false)", null);
        startBackgroundTick();
        bgHandler.postDelayed(() ->
        {
            stopBackgroundTick();
            webView.onResume();
            webView.evaluateJavascript("window.__ddtNativeTick=false", null);
            host.log("perf", account.user + " bg tick test ok=" + bgOk + " err=" + bgErr);
        }, ms);
    }

    public void destroy()
    {
        stopBackgroundTick();
        try
        {
            webView.destroy();
        }
        catch (Exception ignored) {}
    }

    public class Bridge
    {
        @JavascriptInterface
        public void onTurn()
        {
            lastTurnAt = System.currentTimeMillis();
            host.onTabTurn(GameTab.this);
        }

        @JavascriptInterface
        public void onTitle(String title)
        {
            handleTitle(title);
        }

        @JavascriptInterface
        public String getAutoPass()
        {
            return autoPass ? "1" : "0";
        }

        @JavascriptInterface
        public void onPick(int x, int y)
        {
            host.log("pick", account.user + " picked (" + x + "," + y + ")");
            pickedPoint = new int[]{x, y};
            MainActivity activity = (MainActivity) ctx;
            activity.runOnUiThread(() -> activity.onFirePointPicked(x, y));
        }

        @JavascriptInterface
        public void log(String msg)
        {
            host.log("page:" + account.user, msg);
        }
    }
}
