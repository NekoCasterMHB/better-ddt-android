package com.betterddt.mobile.protocol
{
    import com.betterddt.mobile.protocol.SignUtil;
    import flash.events.Event;
    import flash.events.EventDispatcher;
    import flash.utils.getTimer;

    /**
     * 登录协议（移植自桌面版 Protocol.cs，逐位一致）。
     * 网络层走 AS3 SocketHttpClient（裸 Socket + Host 头伪装 + 明文 HTTP），AS3 只做流程编排。
     * 返回 LoginResult 事件。
     */
    public class ProtocolService extends EventDispatcher
    {
        public static const LOGIN_DONE:String = "loginDone";

        public static const LOGIN_HOST:String = "ddtgn-login.7road.net";
        public static const LOGIN_IP:String = "175.178.119.218";
        public static const UA:String = "BetterDDTMobile/0.1.0";

        private var _http:SocketHttpClient;

        public function ProtocolService(http:SocketHttpClient)
        {
            _http = http;
        }

        /** 平台 → (登录路径, 签名 KEY)。7road经典 与 7road 同端点。 */
        public static function endpointOf(platform:String):Object
        {
            switch (platform)
            {
                case "4399":  return { path: "/Check4399Login.ashx",  key: SignUtil.KEY_4399 };
                case "7k7k":  return { path: "/Check7k7kLogin.ashx",  key: SignUtil.KEY_7K7K };
                default:      return { path: "/Check7RoadLogin.ashx", key: SignUtil.KEY_7ROAD };
            }
        }

        /**
         * 登录：GET http://175.178.119.218{path}?username=&password=&time=&serverid=&sign=&userkey=
         * 响应 XML: <Result value="true" message="..." url="..."/>
         */
        public function login(user:String, pass:String, serverId:String, platform:String = "7road"):void
        {
            var ep:Object = endpointOf(platform);
            var time:String = String(Math.floor(new Date().time / 1000));
            var sign:String = SignUtil.computeSign(user, pass, time, ep.key);
            var qs:String =
                "username=" + encodeURIComponent(user) +
                "&password=" + encodeURIComponent(pass) +
                "&time=" + time +
                "&serverid=" + encodeURIComponent(serverId) +
                "&sign=" + sign +
                "&userkey=";
            var url:String = "http://" + LOGIN_IP + ep.path + "?" + qs;

            var req:HttpCall = new HttpCall(url, { "Host": LOGIN_HOST, "User-Agent": UA });
            _http.request(req, function(body:String):void
            {
                var r:LoginResult = new LoginResult();
                if (body == null || body.length == 0)
                {
                    r.ok = false;
                    r.message = "服务器无响应（账号可能状态异常，或网络问题）";
                    r.serverEmptyResponse = true;
                }
                else
                {
                    try
                    {
                        var xml:XML = new XML(body);
                        r.ok = (xml.@value.toString() == "true");
                        r.message = xml.@message.toString();
                        r.gameUrl = xml.@url.toString().replace(/&amp;/g, "&");
                    }
                    catch (e:Error)
                    {
                        r.ok = false;
                        r.message = "响应解析失败: " + e.message;
                    }
                }
                dispatchEvent(new LoginEvent(r));
            });
        }
    }
}
