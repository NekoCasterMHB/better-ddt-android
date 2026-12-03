package com.betterddt.mobile.game
{
    import flash.display.DisplayObject;
    import flash.display.Loader;
    import flash.display.Sprite;
    import flash.events.Event;
    import flash.events.IOErrorEvent;
    import flash.events.SecurityErrorEvent;
    import flash.events.TimerEvent;
    import flash.events.UncaughtErrorEvent;
    import flash.net.URLRequest;
    import flash.system.ApplicationDomain;
    import flash.system.LoaderContext;
    import flash.utils.ByteArray;
    import flash.utils.Timer;
    import flash.utils.setTimeout;

    /**
     * 游戏容器：加载主 SWF（远程 URL 或 loadBytes）+ 1000x600 等比缩放黑边 + 超时重试。
     *
     * 真机实测要点（AIR 51 Android）：
     *  1) Loader 必须先 addChild 到显示列表，否则子 SWF 首帧访问 stage 会静默中断、事件永不派发；
     *  2) loadBytes 载入可执行 SWF 需 LoaderContext.allowCodeImport=true 且 securityDomain 为 null；
     *  3) 同一 SWF 偶尔静默不 INIT（时序竞态），无事件时自动重建 Loader 重试（M1 自愈的地基）。
     */
    public class GameContainer extends Sprite
    {
        public static const GAME_W:Number = 1000;
        public static const GAME_H:Number = 600;

        public static var logger:Function = null;

        private static const MAX_ATTEMPTS:int = 4;

        private var _loader:Loader;
        private var _content:DisplayObject;
        private var _watchdog:Timer;
        private var _onFail:Function;
        private var _attempts:int = 0;

        private var _swfUrl:String;
        private var _bytes:ByteArray;
        private var _params:Object;
        private var _fetchBytes:Function;

        public function GameContainer()
        {
            for each (var host:String in [
                "https://ddt.7road.net/crossdomain.xml",
                "https://s1000.ddt.7road.net/crossdomain.xml",
                "https://ddt.wan.com/crossdomain.xml",
                "http://ddts-cdnres.aiykj.com/crossdomain.xml"
            ])
            {
                try { flash.system.Security.loadPolicyFile(host); } catch (e:*) {}
            }
        }

        /**
         * ZWS(LZMA) → FWS：AIR 的 ByteArray.uncompress 支持 lzma（props+size+data 形式），
         * 转换后交给 Loader 走普通未压缩路径，绕开 runtime 的 ZWS 解析不稳定问题。
         */
        public static function normalizeSwf(bytes:ByteArray):ByteArray
        {
            if (bytes == null || bytes.length < 17) return bytes;
            var sig:String = String.fromCharCode(bytes[0], bytes[1], bytes[2]);
            if (sig != "ZWS") return bytes;

            try
            {
                var ver:int = bytes[3];
                bytes.position = 4;
                var fileLen:uint = bytes.readUnsignedInt();
                var compLen:uint = bytes.readUnsignedInt();
                bytes.position = 12;
                var raw:ByteArray = new ByteArray();
                bytes.readBytes(raw, 0, compLen);

                // raw = props(5) + lzma 数据；LZMA 解压需要 props + 8 字节解压长度 + 数据
                var payload:ByteArray = new ByteArray();
                payload.writeBytes(raw, 0, 5);
                payload.writeUnsignedInt(fileLen - 8);
                payload.writeUnsignedInt(0);
                var rest:ByteArray = new ByteArray();
                raw.position = 5;
                raw.readBytes(rest);
                payload.writeBytes(rest);
                payload.position = 0;
                payload.uncompress(flash.utils.CompressionAlgorithm.LZMA);

                var out:ByteArray = new ByteArray();
                out.writeUTFBytes("FWS");
                out.writeByte(ver);
                out.writeUnsignedInt(payload.length + 8);
                payload.position = 0;
                out.writeBytes(payload);
                out.position = 0;
                glog("ZWS->FWS " + bytes.length + " -> " + out.length);
                return out;
            }
            catch (e:Error)
            {
                glog("ZWS convert fail: " + e.message);
                return bytes;
            }
        }

        private static function glog(m:String):void
        {
            if (logger != null) logger("[game] " + m);
        }

        /** 从 SWF URL 的 query 解析 flashvars */
        public static function paramsFromUrl(u:String):Object
        {
            var out:Object = {};
            var q:int = u.indexOf("?");
            if (q < 0) return out;
            var parts:Array = u.substring(q + 1).split("&");
            for each (var pair:String in parts)
            {
                var eq:int = pair.indexOf("=");
                if (eq <= 0) continue;
                out[pair.substring(0, eq)] = decodeURIComponent(pair.substring(eq + 1));
            }
            return out;
        }

        public function load(swfUrl:String, params:Object, onFail:Function, fetchBytes:Function = null):void
        {
            unload();
            _onFail = onFail;
            _swfUrl = swfUrl;
            _params = paramsFromUrl(swfUrl);
            for (var k:String in (params || {})) _params[k] = params[k];
            _fetchBytes = fetchBytes;
            _attempts = 0;

            if (fetchBytes != null)
            {
                fetchBytes(swfUrl, function(bytes:ByteArray):void
                {
                    if (bytes == null)
                    {
                        if (onFail != null) onFail("fetch-bytes-failed");
                        return;
                    }
                    _bytes = bytes;
                    glog("bytes=" + _bytes.length + "，延迟 12s 后加载");
                    startAttempt();
                });
            }
            else
            {
                startAttempt();
            }
        }

        private function startAttempt():void
        {
            if (_attempts >= MAX_ATTEMPTS)
            {
                glog("give up after " + _attempts);
                if (_onFail != null) _onFail("load-timeout");
                return;
            }
            _attempts++;

            _loader = new Loader();
            addChild(_loader); // 必须先进显示列表
            attachListeners();

            try
            {
                if (_bytes != null)
                {
                    var ctx:LoaderContext = new LoaderContext(false, new ApplicationDomain(null));
                    ctx.allowCodeImport = true;
                    glog("attempt " + _attempts + " loadBytes");
                    _loader.loadBytes(_bytes, ctx);
                }
                else
                {
                    glog("attempt " + _attempts + " remote");
                    _loader.load(new URLRequest(_swfUrl), new LoaderContext(true, new ApplicationDomain(null)));
                }
            }
            catch (err:Error)
            {
                glog("throw " + err.message);
            }

            armWatchdog(12000);
        }

        private function attachListeners():void
        {
            var info:Object = _loader.contentLoaderInfo;
            info.addEventListener(Event.INIT, function(e:Event):void
            {
                glog("INIT (attempt " + _attempts + ")");
            });
            info.addEventListener(Event.COMPLETE, function(e:Event):void
            {
                stopWatchdog();
                _content = _loader.content;
                layout();
                glog("COMPLETE");
                dispatchEvent(new Event("gameReady"));
            });
            info.addEventListener(IOErrorEvent.IO_ERROR, function(e:IOErrorEvent):void
            {
                glog("IOError " + e.text);
                stopWatchdog();
                startAttempt();
            });
            info.addEventListener(SecurityErrorEvent.SECURITY_ERROR, function(e:SecurityErrorEvent):void
            {
                glog("SecurityError " + e.text);
                stopWatchdog();
                startAttempt();
            });
            info.uncaughtErrorEvents.addEventListener(UncaughtErrorEvent.UNCAUGHT_ERROR,
                function(e:UncaughtErrorEvent):void { glog("uncaught " + e.error); });
        }

        private function armWatchdog(ms:int):void
        {
            stopWatchdog();
            _watchdog = new Timer(ms, 1);
            _watchdog.addEventListener(TimerEvent.TIMER, function(e:TimerEvent):void
            {
                glog("timeout (attempt " + _attempts + ")");
                detachLoader();
                startAttempt();
            });
            _watchdog.start();
        }

        private function detachLoader():void
        {
            stopWatchdog();
            if (_loader)
            {
                var old:Loader = _loader;
                _loader = null;
                try { old.unload(); } catch (e:*) {}
                if (old.parent == this) removeChild(old);
            }
        }

        public function unload():void
        {
            detachLoader();
            _content = null;
            _bytes = null;
            while (numChildren > 0) removeChildAt(0);
        }

        /** 等比缩放至舞台，留黑边（docs/05） */
        public function layout():void
        {
            if (!stage || !_content) return;
            var s:Number = Math.min(stage.stageWidth / GAME_W, stage.stageHeight / GAME_H);
            _content.scaleX = s;
            _content.scaleY = s;
            _content.x = (stage.stageWidth - GAME_W * s) / 2;
            _content.y = (stage.stageHeight - GAME_H * s) / 2;
        }

        private function stopWatchdog():void
        {
            if (_watchdog)
            {
                _watchdog.stop();
                _watchdog = null;
            }
        }
    }
}
