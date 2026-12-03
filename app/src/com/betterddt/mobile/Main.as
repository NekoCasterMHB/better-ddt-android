package com.betterddt.mobile
{
    import com.betterddt.mobile.game.GameContainer;
    import com.betterddt.mobile.game.PageParser;
    import com.betterddt.mobile.game.TouchMouseMapper;
    import com.betterddt.mobile.protocol.GameUrlBuilder;
    import com.betterddt.mobile.protocol.LoginEvent;
    import com.betterddt.mobile.protocol.SocketHttpClient;
    import com.betterddt.mobile.protocol.HttpCall;
    import com.betterddt.mobile.protocol.ProtocolService;

    import flash.display.Sprite;
    import flash.events.Event;
    import flash.text.TextField;
    import flash.text.TextFieldAutoSize;
    import flash.text.TextFormat;
    import flash.display.Loader;
    import flash.events.IOErrorEvent;
    import flash.events.ProgressEvent;
    import flash.events.SecurityErrorEvent;
    import flash.filesystem.File;
    import flash.filesystem.FileMode;
    import flash.filesystem.FileStream;
    import flash.system.ApplicationDomain;
    import flash.system.LoaderContext;
    import flash.utils.ByteArray;
    import flash.utils.setTimeout;

    /**
     * M0 测试入口：ANE HTTP → 协议登录 → PageParser → Loader 渲染，逐级把状态
     * 显示在屏幕上（M1 换成 Feathers 壳 UI）。
     */
    [SWF(width="1280", height="720", frameRate="60", backgroundColor="#1a1a1a")]
    public class Main extends Sprite
    {
        private var _log:TextField;
        private var _http:SocketHttpClient;
        private var _proto:ProtocolService;
        private var _game:GameContainer;
        private var _mapper:TouchMouseMapper;
        private var _pageUrl:String = "";

        public function Main()
        {
            _log = new TextField();
            _log.defaultTextFormat = new TextFormat("_sans", 22, 0xffffff);
            _log.multiline = true;
            _log.wordWrap = true;
            _log.width = 1240;
            _log.autoSize = TextFieldAutoSize.LEFT;
            _log.text = "BetterDDT M0 测试\n";
            addChild(_log);

            stage.addEventListener(Event.RESIZE, function(e:Event):void { if (_game) _game.layout(); });

            _http = new SocketHttpClient();
            SocketHttpClient.traceSink = log;
            GameContainer.logger = log;
            log("[M0-2] SocketHttpClient 就绪（AS3 Socket + 自定义 Host），发起登录请求...");

            // 自检：本地未压缩 SWF 的 loadBytes 是否可用（区分 ZWS 与机制问题）
            _proto = new ProtocolService(_http);
            _proto.addEventListener(LoginEvent.LOGIN_DONE, onLogin);
            // 延迟一帧发起，等 ANE 初始化稳定
            setTimeout(function():void
            {
                _proto.login(M0TestAccount.USER, M0TestAccount.PASS, M0TestAccount.SERVER_ID, M0TestAccount.PLATFORM);
            }, 500);
        }




        /** 探针：1MB 位图 SWF 的 loadBytes 是否可靠（判断不稳定是否与游戏 SWF 相关） */


        private function onLogin(e:LoginEvent):void
        {
            var r:* = e.result;
            log("[M0-3] 登录: ok=" + r.ok + " msg=" + r.message);
            if (r.ok && r.gameUrl)
            {
                log("[M0-3] gameUrl=" + r.gameUrl);
                var builder:GameUrlBuilder = new GameUrlBuilder(_http);
                builder.resolve(r.gameUrl, function(pageUrl:String):void
                {
                    if (!pageUrl)
                    {
                        log("[M0-4] 下一跳解析失败");
                        return;
                    }
                    log("[M0-4] Default.aspx=" + pageUrl);
                    fetchPage(pageUrl);
                });
            }
        }

        private function fetchPage(pageUrl:String):void
        {
            _http.request(new HttpCall(pageUrl), function(html:String):void
            {
                if (!html)
                {
                    log("[M0-4] 页面拉取失败");
                    return;
                }
                _pageUrl = pageUrl;
                var parsed:Object = PageParser.parse(html, pageUrl);
                if (!parsed)
                {
                    log("[M0-4] 解析失败：未找到 SWF（页面长度 " + html.length + "）");
                    return;
                }
                log("[M0-4] SWF=" + parsed.swfUrl);
                var keys:String = "";
                for (var k:String in parsed.params) keys += k + " ";
                log("[M0-4] flashvars: " + keys);
                startGame(parsed.swfUrl, parsed.params);
            });
        }

        private function startGame(swfUrl:String, params:Object):void
        {
            _game = new GameContainer();
            addChild(_game);
            _game.addEventListener("gameReady", function(e:Event):void
            {
                log("[M0-5] 游戏渲染中 fps=" + stage.frameRate);
                _mapper = new TouchMouseMapper(_game);
                log("[M0-6] 触屏映射已挂接：请尝试一次普通攻击");
            });
            _game.load(swfUrl, params, function(err:String):void
            {
                log("[M0-5] 加载失败: " + err);
            }, function(url:String, cb:Function):void
            {
                // 静态 SWF 需要浏览器 UA + Referer（裸请求会被服务器直接断开）
                var call:HttpCall = new HttpCall(url, {
                    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36",
                    "Referer": _pageUrl || url
                });
                _http.requestBytes(call, function(bytes:ByteArray, status:String):void
                {
                    if (bytes == null) log("[M0-5] fetch bytes 失败 status=" + status);
                    cb(bytes);
                });
            });
            log("[M0-5] 开始加载 SWF...");
        }

        private function log(s:String):void
        {
            _log.appendText(s + "\n");
            trace(s);
                    if (stage && _log.height > stage.stageHeight)
            {
                _log.y = stage.stageHeight - _log.height;
            }
        }
    }
}
