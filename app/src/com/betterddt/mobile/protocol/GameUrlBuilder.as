package com.betterddt.mobile.protocol
{
    /**
     * 登录响应 url → ddtclientLogin 跳转 → Default.aspx 页面 URL。
     * 桌面版实测：请求登录返回的 url 得到 <pre> 纯文本的下一跳 URL。
     */
    public class GameUrlBuilder
    {
        private var _http:SocketHttpClient;

        public function GameUrlBuilder(http:SocketHttpClient)
        {
            _http = http;
        }

        /**
         * @param loginUrl  LoginResult.gameUrl
         * @param done      成功回调传 Default.aspx 完整 URL；失败传 null
         */
        public function resolve(loginUrl:String, done:Function):void
        {
            _http.request(new HttpCall(loginUrl, { "User-Agent": ProtocolService.UA }), function(body:String):void
            {
                if (body == null)
                {
                    done(null);
                    return;
                }
                // <pre> 纯文本里抓第一个 URL（桌面版同款正则）
                var m:Object = body.match(/https?:\/\/[^\s<>\"']+/);
                if (!m)
                {
                    done(null);
                    return;
                }
                done(m[0].replace(/&amp;/g, "&"));
            });
        }
    }
}
