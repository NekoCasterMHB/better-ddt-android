package com.betterddt.mobile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLDecoder;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 登录协议（移植自桌面版 Protocol.cs，逐位一致）：
 *   sign = swap(md5hex(user+pass+time+KEY))，直连 IP + Host 头伪装。
 */
public class Protocol
{
    public static final String KEY_7ROAD = "DDT_CLIENT_7Road_aIYDUhblcYBSxvlupQVoVPFQLRRCGqAY";
    public static final String KEY_4399 = "DDT_CLIENT_4399_MfNnDZiGsFmdSyBXJyxkYZOVDQsPrPJc";
    public static final String KEY_7K7K = "DDT_CLIENT_7k7k_qXwgVYThjNoJwwiucEATIuAqZbdyBCtE";
    public static final String LOGIN_HOST = "ddtgn-login.7road.net";
    public static final String LOGIN_IP = "175.178.119.218";
    public static final String UA = "BetterDDTMobile/0.2.0";

    private static final int[][] SWAPS = {{3, 13}, {4, 25}, {7, 19}, {10, 21}, {15, 29}};

    public static class LoginResult
    {
        public boolean ok;
        public String message = "";
        public String gameUrl = "";
    }

    public static String computeSign(String user, String pass, String time, String key) throws Exception
    {
        String src = user + pass + time + key;
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] dig = md.digest(src.getBytes("UTF-8"));
        StringBuilder hex = new StringBuilder(32);
        for (byte b : dig) hex.append(String.format("%02x", b));
        char[] c = hex.toString().toCharArray();
        for (int[] sw : SWAPS)
        {
            char t = c[sw[0]];
            c[sw[0]] = c[sw[1]];
            c[sw[1]] = t;
        }
        return new String(c);
    }

    public static LoginResult login(String platform, String user, String pass, String serverId) throws Exception
    {
        String path = "/Check7RoadLogin.ashx";
        String key = KEY_7ROAD;
        if ("4399".equals(platform)) { path = "/Check4399Login.ashx"; key = KEY_4399; }
        else if ("7k7k".equals(platform)) { path = "/Check7k7kLogin.ashx"; key = KEY_7K7K; }

        String time = String.valueOf(System.currentTimeMillis() / 1000);
        String sign = computeSign(user, pass, time, key);
        String qs = "username=" + enc(user) + "&password=" + enc(pass) + "&time=" + time
            + "&serverid=" + enc(serverId) + "&sign=" + sign + "&userkey=";
        String body = httpGet(LOGIN_IP, 80, LOGIN_HOST, path + "?" + qs, UA);

        LoginResult r = new LoginResult();
        if (!body.contains("<Result") && !body.contains("<result"))
        {
            r.message = "非XML响应: " + body.substring(0, Math.min(160, body.length()));
            return r;
        }
        if (body == null || body.isEmpty())
        {
            r.message = "空响应";
            r.message = "服务器无响应";
            return r;
        }
        if (!body.contains("<Result") && !body.contains("<result"))
        {
            r.message = "非XML响应: " + body.substring(0, Math.min(160, body.length()));
            return r;
        }
        Matcher m = Pattern.compile("value=\"([^\"]*)\"[^>]*message=\"([^\"]*)\"[^>]*url=\"([^\"]*)\"").matcher(body);
        boolean found = m.find();
        if (!found)
        {
            m = Pattern.compile("value=\"([^\"]*)\"").matcher(body);
            found = m.find();
        }
        if (found)
        {
            r.ok = "true".equals(m.group(1));
            r.message = m.groupCount() >= 2 ? m.group(2) : "";
            r.gameUrl = m.groupCount() >= 3 ? m.group(3).replace("&amp;", "&") : "";
        }
        else
        {
            r.message = "响应解析失败: " + body.substring(0, Math.min(200, body.length()));
        }
        return r;
    }

    /** 登录返回 url → ddtclientLogin 纯文本下一跳 → Default.aspx 完整 URL */
    public static String resolveGameUrl(String gameUrl) throws Exception
    {
        String host = hostOf(gameUrl);
        String pathQ = pathOf(gameUrl);
        String body = httpGet(host, 80, host, pathQ, UA);
        if (body == null) return null;
        Matcher m = Pattern.compile("https?://[^\\s<>\"']+").matcher(body);
        if (!m.find()) return null;
        return m.group().replace("&amp;", "&");
    }

    // ---------------------------------------------------------------- raw HTTP (Host 头可控)

    public static String httpGet(String host, int port, String hostHeader, String pathAndQuery, String ua) throws IOException
    {
        Socket s = new Socket();
        try
        {
            s.connect(new InetSocketAddress(host, port), 15000);
            s.setSoTimeout(20000);
            String req = "GET " + pathAndQuery + " HTTP/1.1\r\n"
                + "Host: " + hostHeader + "\r\n"
                + "User-Agent: " + ua + "\r\n"
                + "Accept: */*\r\n"
                + "Accept-Encoding: identity\r\n"
                + "Connection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(req.getBytes("UTF-8"));
            os.flush();

            InputStream in = s.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) all.write(buf, 0, n);
            return extractBody(all.toByteArray());
        }
        finally
        {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    private static String extractBody(byte[] raw)
    {
        String text = new String(raw, java.nio.charset.Charset.forName("ISO-8859-1"));
        int idx = text.indexOf("\r\n\r\n");
        if (idx < 0) return "";
        byte[] body = new byte[raw.length - (idx + 4)];
        System.arraycopy(raw, idx + 4, body, 0, body.length);
        try
        {
            return new String(body, "UTF-8");
        }
        catch (Exception e)
        {
            return "";
        }
    }

    private static String hostOf(String url)
    {
        Matcher m = Pattern.compile("^https?://([^/:]+)(?::(\\d+))?").matcher(url);
        if (!m.find()) return null;
        return m.group(1);
    }

    private static String pathOf(String url)
    {
        int i = url.indexOf('/', url.indexOf("//") + 2);
        return i < 0 ? "/" : url.substring(i);
    }

    private static String enc(String s)
    {
        try
        {
            return java.net.URLEncoder.encode(s, "UTF-8");
        }
        catch (Exception e)
        {
            return s;
        }
    }
}
