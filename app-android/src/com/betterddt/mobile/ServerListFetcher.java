package com.betterddt.mobile;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 服务器列表（移植自桌面版 ServerList.cs，规则逐条对齐）：
 *  - 7road / 7road经典：向登录服逐个验证区号（100001 起）；返回「该区号不存在」即无效
 *  - 4399：web.4399.com/ddt/select_server.html，sid="S848" → serverid=848
 *  - 7k7k：无公开列表，兜底 1-10 区（可手填）
 * 结果缓存 12 小时。
 */
public class ServerListFetcher
{
    public static class Server
    {
        public int num;
        public String name = "";
        public String id = "";
        public String title = "";

        @Override
        public String toString()
        {
            return title;
        }
    }

    public interface Callback
    {
        void onDone(List<Server> list, String error, boolean real);
    }

    private static final String WAN_PAGE = "https://ddt.wan.com/server/index.html";
    private static final String PAGE_4399 = "http://web.4399.com/ddt/select_server.html";

    private final SharedPreferences prefs;
    private final ExecutorService pool = Executors.newSingleThreadExecutor();

    public ServerListFetcher(Context ctx)
    {
        prefs = ctx.getSharedPreferences("serverlist", Context.MODE_PRIVATE);
    }

    public void getAsync(String platform, boolean forceRefresh, Callback cb)
    {
        String key = "cache_v2_" + platform;
        String cached = prefs.getString(key, null);
        long ts = prefs.getLong(key + "_ts", 0);
        if (!forceRefresh && cached != null && System.currentTimeMillis() - ts < 12L * 3600 * 1000)
        {
            List<Server> list = parseCache(cached);
            if (!list.isEmpty())
            {
                cb.onDone(list, null, true);
                return;
            }
        }

        pool.execute(() ->
        {
            List<Server> list;
            String err = null;
            switch (platform)
            {
                case "4399":
                    list = fetch4399();
                    break;
                case "7road":
                case "7road经典":
                    list = probe7RoadZones(platform);
                    break;
                default:
                    list = new ArrayList<>();
                    break;
            }
            boolean real = !list.isEmpty();
            if (real)
            {
                saveCache(key, list);
            }
            else
            {
                err = "该渠道没有公开服务器列表，可手填";
                list = builtin(platform);
            }
            cb.onDone(list, err, real);
        });
    }

    // ---------- 7road：并行逐区探测（8 并发，连续 8 个无效即停） ----------
    private List<Server> probe7RoadZones(String platform)
    {
        List<Server> out = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(16);
        try
        {
            final int BATCH = 16;
            final int MAX = 300;
            final int MAX_MISS = 8;
            int n = 1;
            int missRun = 0;
            while (n <= MAX && missRun < MAX_MISS)
            {
                int count = Math.min(BATCH, MAX - n + 1);
                final int start = n;
                List<java.util.concurrent.Future<Boolean>> futures = new ArrayList<>();
                for (int i = 0; i < count; i++)
                {
                    final int zone = start + i;
                    futures.add(pool.submit(() -> zoneExists(zoneId(zone), platform)));
                }
                for (int i = 0; i < count; i++)
                {
                    boolean ok;
                    try
                    {
                        ok = futures.get(i).get();
                    }
                    catch (Exception e)
                    {
                        ok = false;
                    }
                    int zone = start + i;
                    if (ok)
                    {
                        missRun = 0;
                        Server sv = new Server();
                        sv.num = zone;
                        sv.id = zoneId(zone);
                        sv.title = zone + "区（" + sv.id + "）";
                        out.add(sv);
                    }
                    else
                    {
                        missRun++;
                    }
                }
                n += count;
            }
        }
        finally
        {
            pool.shutdownNow();
        }
        Collections.sort(out, (a, b) -> Integer.compare(a.num, b.num));
        return out;
    }

    private static String zoneId(int n)
    {
        return "1000" + (n < 10 ? "0" + n : String.valueOf(n));
    }

    /** 假账号走一次登录，只看区号是否被认可（不登录任何账号） */
    private static boolean zoneExists(String serverId, String platform)
    {
        try
        {
            String path = "/Check7RoadLogin.ashx";
            String key = Protocol.KEY_7ROAD;
            if ("7road".equals(platform) || "7road经典".equals(platform))
            {
                path = "/Check7RoadLogin.ashx";
                key = Protocol.KEY_7ROAD;
            }
            String time = String.valueOf(System.currentTimeMillis() / 1000);
            String sign = Protocol.computeSign("probe_zone_check", "probe_zone_check", time, key);
            String qs = "username=probe_zone_check&password=probe_zone_check&time=" + time
                + "&serverid=" + java.net.URLEncoder.encode(serverId, "UTF-8")
                + "&sign=" + sign + "&userkey=";
            String body = Protocol.httpGet(Protocol.LOGIN_IP, 80, Protocol.LOGIN_HOST,
                path + "?" + qs, Protocol.UA);
            return body != null && !body.isEmpty() && !body.contains("该区号不存在");
        }
        catch (Exception e)
        {
            return false;
        }
    }

    // ---------- 4399：官方 JSONP 优先，失败再退回 HTML ----------
    private List<Server> fetch4399()
    {
        List<Server> fast = fetch4399Json();
        if (!fast.isEmpty()) return fast;
        return fetch4399Html();
    }

    private List<Server> fetch4399Json()
    {
        List<Server> out = new ArrayList<>();
        try
        {
            String raw = httpGetFollowing(
                "https://web.4399.com/games.php?page=1&totalPage=1&game=ddts&jsoncallback=ddtServers");
            int a = raw.indexOf('(');
            int b = raw.lastIndexOf(')');
            if (a < 0 || b <= a) return out;
            JSONObject root = new JSONObject(raw.substring(a + 1, b));
            JSONObject data = root.optJSONObject("data");
            if (data == null) return out;
            java.util.Iterator<String> keys = data.keys();
            while (keys.hasNext())
            {
                JSONObject o = data.optJSONObject(keys.next());
                if (o == null) continue;
                String id = o.optString("id", "");
                String numStr = id.replaceAll("[^0-9]", "");
                if (numStr.isEmpty()) continue;
                int num = Integer.parseInt(numStr);
                String name = o.optString("name", "").trim();
                Server s = new Server();
                s.num = num;
                s.id = String.valueOf(num);
                s.name = name;
                s.title = "S" + num + (name.isEmpty() ? "" : " " + name);
                out.add(s);
            }
            Collections.sort(out, (x, y) -> Integer.compare(x.num, y.num));
        }
        catch (Exception ignored) {}
        return out;
    }

    private List<Server> fetch4399Html()
    {
        List<Server> out = new ArrayList<>();
        try
        {
            String html = httpGetFollowing("http://web.4399.com/ddt/select_server.html");
            if (html == null || html.isEmpty()) return out;
            Pattern p = Pattern.compile(
                "<li[^>]*sid=\"S(\\d+)\"[^>]*>.*?<span class=\"ser_m[^\"]*\">\\s*([^<]+?)\\s*</span>",
                Pattern.DOTALL);
            Matcher m = p.matcher(html);
            Set<Integer> seen = new HashSet<>();
            while (m.find())
            {
                int num;
                try
                {
                    num = Integer.parseInt(m.group(1));
                }
                catch (Exception e)
                {
                    continue;
                }
                if (!seen.add(num)) continue;
                String name = m.group(2).replace("&nbsp;", " ").replaceAll("\\s+", " ").trim();
                Server s = new Server();
                s.num = num;
                s.id = String.valueOf(num);
                s.name = name;
                s.title = "S" + num + " " + name;
                out.add(s);
            }
        }
        catch (Exception ignored) {}
        return out;
    }

    /** 跟随重定向的 HTTP(S) 抓取（4399 会 301 到 https） */
    private static String httpGetFollowing(String url) throws Exception
    {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
        int code = conn.getResponseCode();
        java.io.InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (is == null) return "";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        conn.disconnect();
        String ct = conn.getContentType();
        java.nio.charset.Charset cs = java.nio.charset.Charset.forName("UTF-8");
        if (ct != null)
        {
            java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("charset=([A-Za-z0-9_-]+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(ct);
            if (m.find())
            {
                String name = m.group(1).toLowerCase(java.util.Locale.ROOT);
                if (name.equals("gb2312") || name.equals("gbk")) cs = java.nio.charset.Charset.forName("GBK");
            }
        }
        return new String(bos.toByteArray(), cs);
    }

    // ---------- 兜底 ----------
    private static List<Server> builtin(String platform)
    {
        List<Server> out = new ArrayList<>();
        boolean numeric = "4399".equals(platform) || "7k7k".equals(platform);
        for (int i = 1; i <= 10; i++)
        {
            Server s = new Server();
            s.num = i;
            s.id = numeric ? String.valueOf(i) : ("1000" + (i < 10 ? "0" + i : String.valueOf(i)));
            s.name = "第" + i + "区";
            s.title = i + "区";
            out.add(s);
        }
        return out;
    }

    /** 从本地缓存里按 serverId 反查显示名（"1区" / "S848 名称"），找不到返回 "" */
    public String cachedName(String platform, String id)
    {
        String cached = prefs.getString("cache_v2_" + platform, null);
        if (cached == null) return "";
        for (String line : cached.split(String.valueOf((char) 10)))
        {
            String[] f = line.split("	");
            if (f.length >= 3 && f[1].equals(id))
            {
                String title = f[2];
                int p1 = title.indexOf('（');
                if (p1 > 0) return title.substring(0, p1); // "1区（100001）" -> "1区"
                return title;
            }
        }
        return "";
    }

    // ---------- 缓存 ----------
    private void saveCache(String key, List<Server> list)
    {
        StringBuilder sb = new StringBuilder();
        for (Server s : list)
        {
            sb.append(s.num).append('\t').append(s.id).append('\t')
                .append(s.title.replace("\t", " ")).append('\n');
        }
        prefs.edit().putString(key, sb.toString())
            .putLong(key + "_ts", System.currentTimeMillis()).apply();
    }

    private List<Server> parseCache(String text)
    {
        List<Server> out = new ArrayList<>();
        for (String line : text.split("\n"))
        {
            String[] f = line.split("\t");
            if (f.length < 3) continue;
            Server s = new Server();
            s.num = Integer.parseInt(f[0]);
            s.id = f[1];
            s.title = f[2];
            out.add(s);
        }
        return out;
    }
}
