package com.betterddt.mobile.protocol
{
    public class HttpCall
    {
        public var url:String;
        public var headers:Object;

        public function HttpCall(url:String, headers:Object = null)
        {
            this.url = url;
            this.headers = headers || {};
        }
    }
}
