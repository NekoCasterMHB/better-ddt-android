package com.betterddt.mobile.nativebridge;

import com.adobe.fre.FREContext;
import com.adobe.fre.FREFunction;
import com.adobe.fre.FREObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * ANE 上下文：
 *  - request(id, url, headerStr)：后台线程发 GET，完成后 dispatchStatusEventAsync("httpResponse")
 *  - takeLastResponse()：取最近一次响应，格式 "id\n状态\n正文"
 *
 * 关键能力：自定义 Host 头（协议伪装 ddtgn-login.7road.net 直连 IP）+ 明文 HTTP。
 */
public class NativeBridgeContext extends FREContext
{
    private String lastResponse = null;
    private final Object lock = new Object();

    @Override
    public Map<String, FREFunction> getFunctions()
    {
        Map<String, FREFunction> map = new HashMap<String, FREFunction>();
        map.put("request", new RequestFunction());
        map.put("takeLastResponse", new TakeLastResponseFunction());
        return map;
    }

    @Override
    public void dispose()
    {
    }

    void doRequest(final String id, final String url, final String headerStr)
    {
        new Thread(new Runnable()
        {
            @Override
            public void run()
            {
                String status = "OK";
                String body = "";
                HttpURLConnection conn = null;
                try
                {
                    conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(15000);
                    conn.setInstanceFollowRedirects(false);
                    // headerStr 行格式: "name\tvalue\n"
                    String[] lines = headerStr.split("\n");
                    for (String line : lines)
                    {
                        int t = line.indexOf('\t');
                        if (t <= 0) continue;
                        conn.setRequestProperty(line.substring(0, t), line.substring(t + 1));
                    }
                    int code = conn.getResponseCode();
                    InputStream is = (code >= 400) ? conn.getErrorStream() : conn.getInputStream();
                    body = readAll(is);
                    if (code >= 400) status = "HTTP" + code;
                }
                catch (Exception e)
                {
                    status = "ERR";
                    body = String.valueOf(e.getMessage());
                }
                finally
                {
                    if (conn != null) conn.disconnect();
                }
                synchronized (lock)
                {
                    lastResponse = id + "\n" + status + "\n" + body;
                }
                dispatchStatusEventAsync("httpResponse", "httpResponse");
            }
        }, "BetterDDT-HTTP").start();
    }

    String takeLast()
    {
        synchronized (lock)
        {
            String r = lastResponse;
            lastResponse = null;
            return r;
        }
    }

    private static String readAll(InputStream is)
    {
        if (is == null) return "";
        try
        {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
            is.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
        catch (Exception e)
        {
            return "";
        }
    }

    public static class RequestFunction implements FREFunction
    {
        @Override
        public FREObject call(FREContext ctx, FREObject[] args)
        {
            try
            {
                String id = args[0].getAsString();
                String url = args[1].getAsString();
                String headerStr = args[2].getAsString();
                ((NativeBridgeContext) ctx).doRequest(id, url, headerStr);
            }
            catch (Exception e)
            {
                ctx.dispatchStatusEventAsync("httpError", String.valueOf(e.getMessage()));
            }
            return null;
        }
    }

    public static class TakeLastResponseFunction implements FREFunction
    {
        @Override
        public FREObject call(FREContext ctx, FREObject[] args)
        {
            try
            {
                String r = ((NativeBridgeContext) ctx).takeLast();
                return r == null ? null : FREObject.newObject(r);
            }
            catch (Exception e)
            {
                return null;
            }
        }
    }
}
