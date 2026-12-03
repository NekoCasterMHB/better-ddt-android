package com.betterddt.mobile.protocol
{
    import flash.utils.ByteArray;

    /**
     * sign 算法：md5hex(user+pass+time+key) 小写 32 位 + 固定位互换。
     * 与桌面版 Protocol.cs / docs 04 文档逐位一致。
     */
    public class SignUtil
    {
        public static const KEY_7ROAD:String = "DDT_CLIENT_7Road_aIYDUhblcYBSxvlupQVoVPFQLRRCGqAY";
        public static const KEY_4399:String = "DDT_CLIENT_4399_MfNnDZiGsFmdSyBXJyxkYZOVDQsPrPJc";
        public static const KEY_7K7K:String = "DDT_CLIENT_7k7k_qXwgVYThjNoJwwiucEATIuAqZbdyBCtE";

        private static const SWAPS:Array = [ [3, 13], [4, 25], [7, 19], [10, 21], [15, 29] ];

        public static function computeSign(user:String, pass:String, time:String, key:String):String
        {
            var md5hex:String = md5Utf8(user + pass + time + key);
            var chars:Array = md5hex.split("");
            for (var i:int = 0; i < SWAPS.length; i++)
            {
                var a:int = SWAPS[i][0], b:int = SWAPS[i][1];
                var t:String = chars[a];
                chars[a] = chars[b];
                chars[b] = t;
            }
            return chars.join("");
        }

        /** UTF-8 输入的 MD5，输出 32 位小写 hex */
        public static function md5Utf8(text:String):String
        {
            var bytes:ByteArray = new ByteArray();
            bytes.writeUTFBytes(text);
            return md5BytesHex(bytes);
        }

        // —— MD5 实现（AIR 无内置 MD5，自带标准实现，RFC 1321） ——
        private static function md5BytesHex(input:ByteArray):String
        {
            var bytes:ByteArray = new ByteArray();
            bytes.writeBytes(input);
            var len:uint = bytes.length;
            var nBlocks:uint = ((len + 8) >> 6) + 1;
            var totalLen:uint = nBlocks * 16;
            var x:Array = new Array(totalLen);
            for (var i:uint = 0; i < totalLen; i++) x[i] = 0;
            bytes.position = 0;
            for (i = 0; i < len; i++) x[i >> 2] |= (bytes.readByte() & 0xff) << ((i % 4) * 8);
            x[len >> 2] |= 0x80 << ((len % 4) * 8);
            x[totalLen - 2] = len * 8;

            var a:int = 1732584193, b:int = -271733879, c:int = -1732584194, d:int = 271733878;
            var olda:int, oldb:int, oldc:int, oldd:int;
            for (var j:uint = 0; j < nBlocks; j++)
            {
                var base:uint = j * 16;
                olda = a; oldb = b; oldc = c; oldd = d;
                for (var k:uint = 0; k < 64; k++)
                {
                    var f:int, g:uint;
                    if (k < 16)      { f = (b & c) | (~b & d);        g = k; }
                    else if (k < 32) { f = (d & b) | (~d & c);        g = (5 * k + 1) % 16; }
                    else if (k < 48) { f = b ^ c ^ d;                 g = (3 * k + 5) % 16; }
                    else             { f = c ^ (b | ~d);              g = (7 * k) % 16; }
                    var tmp:int = d;
                    d = c;
                    c = b;
                    b = b + leftRotate(a + f + x[base + g] + MD5_T[k], MD5_S[k]);
                    a = tmp;
                }
                a += olda; b += oldb; c += oldc; d += oldd;
            }
            var out:ByteArray = new ByteArray();
            writeLE(out, a); writeLE(out, b); writeLE(out, c); writeLE(out, d);
            var hex:String = "";
            out.position = 0;
            while (out.bytesAvailable)
            {
                var v:uint = out.readByte() & 0xff;
                hex += (v < 16 ? "0" : "") + v.toString(16);
            }
            return hex;
        }

        private static function writeLE(out:ByteArray, v:int):void
        {
            out.writeByte(v & 0xff);
            out.writeByte((v >>> 8) & 0xff);
            out.writeByte((v >>> 16) & 0xff);
            out.writeByte((v >>> 24) & 0xff);
        }

        private static function leftRotate(v:int, shift:int):int
        {
            return ((v << shift) | (v >>> (32 - shift)));
        }

        private static const MD5_S:Array = [
            7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
            5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
            4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
            6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21 ];

        private static const MD5_T:Array = [
            0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee,
            0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
            0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be,
            0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
            0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa,
            0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
            0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed,
            0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
            0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c,
            0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
            0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05,
            0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
            0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039,
            0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
            0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1,
            0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391 ];
    }
}
