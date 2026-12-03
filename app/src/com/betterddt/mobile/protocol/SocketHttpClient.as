package com.betterddt.mobile.protocol
{
    import flash.events.Event;
    import flash.events.IOErrorEvent;
    import flash.events.ProgressEvent;
    import flash.events.SecurityErrorEvent;
    import flash.net.Socket;
    import flash.utils.ByteArray;
    

    /**
     * 纯 AS3 的 HTTP 客户端（AIR 应用沙箱可用裸 Socket）：
     *  - 支持自定义 Host 头（协议伪装 ddtgn-login.7road.net 直连 IP）
     *  - 明文 HTTP（协议本身是 http，无 TLS 需求）
     *  - 响应读取：Content-Length / chunked / 连接关闭三种收尾
     *  - request() 返回 UTF 文本；requestBytes() 返回原始字节（SWF 等二进制用）
     */
    public class SocketHttpClient
    {
        public static var traceSink:Function = null;

        private static function slog(msg:String):void
        {
            if (traceSink != null) traceSink("[net] " + msg);
        }

        public function request(call:HttpCall, done:Function):void
        {
            requestBytes(call, function(bytes:ByteArray, status:String = null):void
            {
                done(bytes == null ? null : bytesToUtf8(bytes));
            });
        }

        public function requestBytes(call:HttpCall, done:Function):void
        {
            var url:Object = parseUrl(call.url);
            if (!url)
            {
                done(null);
                return;
            }

            var sock:Socket = new Socket();
            var finished:Boolean = false;
            var headerDone:Boolean = false;
            var headerBuf:ByteArray = new ByteArray();
            var body:ByteArray = new ByteArray();
            var statusLine:String = "";
            var location:String = "";
            var contentLength:int = -1;
            var chunked:Boolean = false;

            var host:String = call.headers["Host"] || url.host;
            var ua:String = call.headers["User-Agent"] || ProtocolService.UA;

            function finish():void
            {
                if (finished) return;
                finished = true;
                try { sock.close(); } catch (e:*) {}
                done(body.length > 0 || contentLength == 0 ? body : null, statusLine);
            }

            sock.addEventListener(Event.CONNECT, function(e:Event):void
            {
                slog("GET " + url.host + url.path);
                var path:String = url.path + (url.query ? "?" + url.query : "");
                var req:String =
                    "GET " + path + " HTTP/1.1\r\n" +
                    "Host: " + host + "\r\n" +
                    "User-Agent: " + ua + "\r\n" +
                    "Accept: */*\r\n" +
                    "Accept-Encoding: identity\r\n" +
                    "Connection: close\r\n" +
                    "\r\n";
                sock.writeUTFBytes(req);
                sock.flush();
                // slog req
            });

            sock.addEventListener(ProgressEvent.SOCKET_DATA, function(e:Event):void
            {
                // slog chunk
                sock.readBytes(headerDone ? body : headerBuf, headerDone ? body.length : headerBuf.length, 0);

                if (!headerDone)
                {
                    // 在头部缓冲里找 \r\n\r\n
                    var idx:int = findDoubleCRLF(headerBuf);
                    if (idx < 0) return;

                    var headStr:String = bytesToString(headerBuf);
                    statusLine = headStr.substring(0, headStr.indexOf("\r\n"));
                    location = headerValue(headStr, "location");
                    var lower:String = headStr.toLowerCase();
                    var cl:Object = lower.match(/content-length:\s*(\d+)/);
                    contentLength = cl ? parseInt(cl[1]) : -1;
                    chunked = /transfer-encoding:\s*chunked/.test(lower);

                    headerDone = true;
                    // 头缓冲里 idx+4 之后的部分是 body 开头
                    var rest:ByteArray = new ByteArray();
                    headerBuf.position = idx + 4;
                    headerBuf.readBytes(rest);
                    body.writeBytes(rest);
                    headerBuf.clear();
                }

                if (chunked)
                {
                    if (isChunkedComplete(body)) finish();
                }
                else if (contentLength >= 0)
                {
                    if (body.length >= contentLength) finish();
                }
                // 无长度且未关连接：等 Event.CLOSE
            });

            sock.addEventListener(IOErrorEvent.IO_ERROR, function(e:IOErrorEvent):void
            {
                if (!finished)
                {
                    if (headerDone && body.length > 0) finish();
                    else done(null, "io:" + e.text);
                }
            });
            sock.addEventListener(SecurityErrorEvent.SECURITY_ERROR, function(e:SecurityErrorEvent):void
            {
                if (!finished) done(null, "sec:" + e.text);
            });
            sock.addEventListener(Event.CLOSE, function(e:Event):void
            {
                slog("closed " + body.length + "B");
                if (!finished)
                {
                    if (headerDone && contentLength < 0 && !chunked) finish();
                    else done(null, statusLine || "closed-early(" + body.length + "B)");
                }
            });

            sock.connect(url.host, url.port);
        }

        /** 3xx 时返回 Location（供调用方自行跟随） */
        public static function redirectOf(statusOrFull:String):String
        {
            return headerValue(statusOrFull, "location");
        }

        // —— 内部工具 ——

        private static function findDoubleCRLF(buf:ByteArray):int
        {
            // 头部在缓冲区开头，只扫前 16KB（大 body 不参与头部匹配）
            var n:int = buf.length;
            if (n < 4) return -1;
            var limit:int = Math.min(n, 16384);
            buf.position = 0;
            var s:String = buf.readMultiByte(limit, "iso-8859-1"); // 字节精确，二进制安全
            var idx:int = s.indexOf("\r\n\r\n");
            return idx < 0 ? -1 : idx;
        }

        private static function bytesToUtf8(buf:ByteArray):String
        {
            var old:uint = buf.position;
            buf.position = 0;
            var s:String = buf.readUTFBytes(buf.length);
            buf.position = old;
            return s;
        }

        private static function bytesToString(buf:ByteArray):String
        {
            var old:uint = buf.position;
            buf.position = 0;
            var s:String = buf.readMultiByte(buf.length, "iso-8859-1"); // 字节精确
            buf.position = old;
            return s;
        }

        private static function headerValue(headers:String, name:String):String
        {
            var m:Object = headers.match(new RegExp(name + ":\\s*([^\\r\\n]+)", "i"));
            return m ? m[1] : "";
        }

        private static function isChunkedComplete(body:ByteArray):Boolean
        {
            var raw:String = bytesToString(body);
            var pos:int = 0;
            while (true)
            {
                var nl:int = raw.indexOf("\r\n", pos);
                if (nl < 0) return false;
                var size:int = parseInt(raw.substring(pos, nl).split(";")[0], 16);
                if (isNaN(size)) return false;
                if (size == 0) return true;
                if (raw.length < nl + 2 + size + 2) return false;
                pos = nl + 2 + size + 2;
            }
            return false; // 循环内必然 return，编译器要求的兜底
        }

        private static function parseUrl(u:String):Object
        {
            var m:Object = u.match(/^http:\/\/([^\/:]+)(?::(\d+))?(\/[^\?]*)?(\?.*)?$/i);
            if (!m) return null;
            return {
                host: m[1],
                port: m[2] ? parseInt(m[2]) : 80,
                path: m[3] || "/",
                query: m[4] ? m[4].substring(1) : ""
            };
        }
    }
}
