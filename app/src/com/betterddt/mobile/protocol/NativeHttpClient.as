package com.betterddt.mobile.protocol
{
    import flash.events.StatusEvent;
    import flash.external.ExtensionContext;

    /**
     * ANE NativeHttpClient 的 AS3 侧封装。
     * ANE 回调约定：status 事件 level 为 callId，body 格式 "OK\n<body>" 或 "ERR\n<msg>"。
     * 只走 String 交换（docs/03 约定）。
     */
    public class NativeHttpClient
    {
        private var _ctx:ExtensionContext;
        private var _pending:Object = {};
        private var _nextId:int = 1;

        public function NativeHttpClient()
        {
            _ctx = ExtensionContext.createExtensionContext("com.betterddt.mobile.NativeBridge", null);
            if (_ctx)
            {
                _ctx.addEventListener(StatusEvent.STATUS, onStatus);
            }
        }

        public function get available():Boolean
        {
            return _ctx != null;
        }

        /**
         * 发起 GET。
         * @param call  HttpCall（url + headers，headers 含伪装 Host）
         * @param done  回调：成功传响应正文（String），失败传 null
         */
        public function request(call:HttpCall, done:Function):void
        {
            if (!_ctx)
            {
                done(null);
                return;
            }
            var id:String = String(_nextId++);
            _pending[id] = done;
            var headerStr:String = "";
            for (var k:String in call.headers)
            {
                headerStr += k + "\t" + call.headers[k] + "\n";
            }
            _ctx.call("request", id, call.url, headerStr);
        }

        private function onStatus(e:StatusEvent):void
        {
            if (e.level != "httpResponse") return;
            var payload:String = String(_ctx.call("takeLastResponse"));
            if (payload == null) return;
            var sep:int = payload.indexOf("\n");
            var id:String = payload.substring(0, sep);
            var rest:String = payload.substring(sep + 1);
            var line:int = rest.indexOf("\n");
            var status:String = line >= 0 ? rest.substring(0, line) : rest;
            var body:String = line >= 0 ? rest.substring(line + 1) : "";

            var done:Function = _pending[id];
            if (done != null)
            {
                delete _pending[id];
                done(status == "OK" ? body : null);
            }
        }
    }
}
