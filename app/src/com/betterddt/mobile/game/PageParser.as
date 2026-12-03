package com.betterddt.mobile.game
{
    /**
     * Default.aspx HTML → 主 SWF 地址 + flashvars（docs/03 加载管线第 3 步）。
     * 规则表 JSON 化，官方页面结构变化时可热更新（docs/07 风险 6）。
     */
    public class PageParser
    {
        public static var rules:Object = {
            swfPatterns: [
                "<embed[^>]+src\\s*=\\s*[\"']([^\"']+\\.swf[^\"']*)[\"']",
                "<object[^>]+data\\s*=\\s*[\"']([^\"']+\\.swf[^\"']*)[\"']",
                "<object[^>]+classid[^>]*>\\s*<param[^>]+name\\s*=\\s*[\"']movie[\"'][^>]+value\\s*=\\s*[\"']([^\"']+\\.swf[^\"']*)[\"']",
                "src\\s*=\\s*[\"']([^\"']+\\.swf[^\"']*)[\"']"
            ],
            varsParam: "flashvars",
            varPattern: "([A-Za-z][A-Za-z0-9_]*)\\s*=\\s*([^&\"'<>\\s]+)"
        };

        /**
         * @param html  Default.aspx 页面源码
         * @param pageUrl  页面 URL（解析相对 SWF 路径用）
         * @return { swfUrl, params } 或 null
         */
        public static function parse(html:String, pageUrl:String):Object
        {
            if (!html) return null;

            var swfUrl:String = null;
            for (var i:int = 0; i < rules.swfPatterns.length; i++)
            {
                var m:Object = html.match(new RegExp(rules.swfPatterns[i], "i"));
                if (m)
                {
                    swfUrl = decodeEntities(m[1]);
                    break;
                }
            }
            if (!swfUrl) return null;
            swfUrl = absolutize(swfUrl, pageUrl);

            // flashvars：object>param / embed 的 flashvars 属性，或页面 JS 里的变量注入
            var params:Object = {};
            var v:Object = html.match(new RegExp(rules.varsParam + "\\s*=\\s*[\"']([^\"']*)[\"']", "i"));
            var varSrc:String = v ? v[1] : html;
            var vr:Object;
            var vp:RegExp = new RegExp(rules.varPattern, "g");
            while ((vr = vp.exec(varSrc)) != null)
            {
                var name:String = vr[1];
                if (name == "flashvars" || params[name] !== undefined) continue;
                params[name] = decodeEntities(vr[2]);
            }

            return { swfUrl: swfUrl, params: params };
        }

        /** 相对路径 → 绝对 URL（基于页面 host） */
        public static function absolutize(src:String, pageUrl:String):String
        {
            if (/^https?:\/\//i.test(src)) return src;
            var m:Object = pageUrl.match(/^(https?:\/\/[^\/]+)/i);
            if (!m) return src;
            var root:String = m[1];
            if (src.charAt(0) == "/") return root + src;
            // 相对当前目录
            var dir:Object = pageUrl.match(/^(https?:\/\/.+\/)[^\/]*$/i);
            return (dir ? dir[1] : root + "/") + src;
        }

        private static function decodeEntities(s:String):String
        {
            return s.replace(/&amp;/g, "&")
                    .replace(/&lt;/g, "<")
                    .replace(/&gt;/g, ">")
                    .replace(/&quot;/g, "\"")
                    .replace(/&#39;/g, "'");
        }
    }
}
