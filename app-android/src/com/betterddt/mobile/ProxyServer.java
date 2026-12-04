package com.betterddt.mobile;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地网关（127.0.0.1:随机端口）：
 *   GET /p/<scheme>/<host[:port]>/<path>?<query>  → 上游 HTTP 反向代理（HTML/XML 做绝对 URL 重写 + Ruffle 注入）
 *   GET /ws-tcp?host=&port=                       → WebSocket ↔ TCP 隧道（给 Ruffle socketProxy 用）
 *   GET /__ruffle/*                               → 内置 Ruffle 资源
 *   GET /__inject.js                              → Ruffle 接管脚本
 */
public class ProxyServer
{
    private static final String RUFFLE_PREFIX = "/__ruffle/";
    private static final String[] PROXY_HOST_SUFFIXES = {
        "7road.net", "wan.com", "aiykj.com", "4399.com", "7k7k.com",
        "ddtgm.cn", "ddtgm.lol"
    };

    private final MainActivity activity;
    private final ServerSocket serverSocket;
    private final int port;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Map<String, String> cookies = new ConcurrentHashMap<>();
    private final java.io.File cacheDir;
    private volatile boolean running = true;

    /** Ruffle socketProxy 目标：游戏服 host/port（由登录/页面决定，默认值见 MainActivity） */
    public volatile String gameSocketHost = "";
    public volatile int gameSocketPort = 0;

    public ProxyServer(MainActivity activity) throws IOException
    {
        this.activity = activity;
        this.cacheDir = new java.io.File(activity.getCacheDir(), "gw");
        this.cacheDir.mkdirs();
        this.serverSocket = new ServerSocket();
        // 固定端口：WebView 的同源存储（localStorage/SharedObject）按 origin 隔离，
        // 端口每次变化会导致「缓存永远为空」，游戏每次登录都提示开启本地存储。
        int desiredPort = 38471;
        try
        {
            this.serverSocket.bind(new InetSocketAddress("127.0.0.1", desiredPort));
        }
        catch (java.io.IOException e)
        {
            // 端口被占（如旧进程）：退化为随机端口
            this.serverSocket.bind(new InetSocketAddress("127.0.0.1", 0));
        }
        this.port = serverSocket.getLocalPort();
        pool.execute(this::acceptLoop);
        log("gateway listening 127.0.0.1:" + port);
    }

    public int port()
    {
        return port;
    }

    private void acceptLoop()
    {
        while (running)
        {
            try
            {
                final Socket s = serverSocket.accept();
                pool.execute(() -> handle(s));
            }
            catch (IOException e)
            {
                if (running) log("accept error: " + e);
            }
        }
    }

    // ---------------------------------------------------------------- request handling

    private void handle(Socket socket)
    {
        try
        {
            socket.setSoTimeout(30000);
            InputStream in = socket.getInputStream();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty())
            {
                int c = line.indexOf(':');
                if (c > 0) headers.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
            }

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String target = parts[1];

            if (target.startsWith("/ws-tcp") && "websocket".equalsIgnoreCase(headers.get("upgrade")))
            {
                handleWebSocket(socket, in, headers, target);
                return;
            }
            if (target.startsWith(RUFFLE_PREFIX))
            {
                String rel = target.substring(RUFFLE_PREFIX.length());
                int q = rel.indexOf('?');
                if (q >= 0) rel = rel.substring(0, q);
                serveAsset(socket, "ruffle/" + rel);
                return;
            }
            if (target.startsWith("/test.html") || target.startsWith("/ziptest.swf")
                || target.startsWith("/keytest.html") || target.startsWith("/keyspy.swf"))
            {
                serveAsset(socket, target.substring(1));
                return;
            }
            if (target.startsWith("/__fonts/"))
            {
                serveAsset(socket, "fonts/" + target.substring("/__fonts/".length()));
                return;
            }
            if (target.startsWith("/__inject.js"))
            {
                serveAsset(socket, "inject.js");
                return;
            }
            if (target.startsWith("/p/"))
            {
                proxy(socket, method, target, headers);
                return;
            }
            if (target.equals("/") || target.startsWith("/__status"))
            {
                respondText(socket, 200, "text/plain; charset=utf-8", "BetterDDT gateway ok, port=" + port);
                return;
            }
            respondText(socket, 404, "text/plain; charset=utf-8", "not found: " + target);
        }
        catch (Exception e)
        {
            log("handle error: " + e);
        }
        finally
        {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private void serveAsset(Socket socket, String name) throws IOException
    {
        try (InputStream is = activity.getAssets().open(name))
        {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            String cache;
            if (name.endsWith(".js")) cache = "no-cache";
            else if (name.startsWith("ruffle/") || name.startsWith("fonts/"))
                cache = "public, max-age=31536000, immutable";
            else cache = "no-cache";
            log("asset " + name + " " + bos.size());
            respondBytes(socket, 200, mimeOf(name), bos.toByteArray(), cache);
        }
        catch (IOException e)
        {
            log("asset-404 " + name);
            respondText(socket, 404, "text/plain", "asset missing: " + name);
        }
    }

    // ---------------------------------------------------------------- reverse proxy

    /** /p/<scheme>/<host[:port]>/<path>?<query> */
    private void proxy(Socket socket, String method, String target, Map<String, String> headers) throws IOException
    {
        String rest = target.substring(3); // skip "/p/"
        int s1 = rest.indexOf('/');
        if (s1 <= 0) { respondText(socket, 400, "text/plain", "bad proxy path"); return; }
        String scheme = rest.substring(0, s1);
        String rest2 = rest.substring(s1 + 1);
        int s2 = rest2.indexOf('/');
        String host = s2 < 0 ? rest2 : rest2.substring(0, s2);
        String path = s2 < 0 ? "/" : rest2.substring(s2);
        if (path.isEmpty()) path = "/";

        String upstream = scheme + "://" + host + path;
        String pathOnly = path;
        int pq = pathOnly.indexOf('?');
        if (pq >= 0) pathOnly = pathOnly.substring(0, pq);
        boolean cacheable = isCacheable(pathOnly);
        String cacheKey = cacheKeyOf(cacheKeyUrl(upstream));
        byte[] cached = readCache(cacheKey);
        if (cached != null && "GET".equals(method))
        {
            String cacheMime = readCacheMime(cacheKey);
            log("cache hit " + cached.length + "B " + upstream);
            respondBytes(socket, 200, cacheMime != null ? cacheMime : mimeOf(pathOnly), cached,
                cacheable ? "public, max-age=3600" : "no-store");
            return;
        }
        log(method + " " + upstream);

        // 瞬态网络错误（连接被重置/中断）重试：游戏加载器拿到 502 会卡在黑屏，
        // 之前 resourceUpFile.xml 一次 SocketException 就让整个 Loading 停在半路。
        int attempts = "GET".equals(method) ? 3 : 1;
        Upstream up = null;
        Exception lastError = null;
        for (int attempt = 0; attempt < attempts && up == null; attempt++)
        {
            try
            {
                up = fetchUpstream(method, upstream, host, headers);
            }
            catch (Exception e)
            {
                lastError = e;
                if (attempt + 1 < attempts)
                {
                    log("proxy retry " + (attempt + 1) + " " + upstream + " : " + e);
                    try { Thread.sleep(200L * (attempt + 1)); }
                    catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                }
            }
        }
        if (up == null)
        {
            log("proxy fail " + upstream + " : " + lastError);
            respondText(socket, 502, "text/plain; charset=utf-8", "upstream error: " + lastError);
            return;
        }

        int code = up.code;
        byte[] body = up.body != null ? up.body : new byte[0];
        String mime = up.contentType != null ? up.contentType : mimeOf(pathOnly);
        String lower = mime.toLowerCase(Locale.ROOT);
        boolean looksBinary = body.length > 3 &&
            (body[0] == 'Z' || body[0] == 'C' || body[0] == 'F') &&
            (body[1] == 'W' || body[1] == 'S') && body[2] == 'S';
        if (looksBinary) lower = "binary";
        if (lower.contains("text/html") || lower.contains("xml") || lower.contains("javascript")
            || lower.contains("json") || lower.contains("text/css"))
        {
            Charset cs = charsetOf(up.contentType, body);
            String text = decodeStrict(body, cs);
            if (text == null)
            {
                // 编码判断错误：绝不能改写，原样透传（否则会破坏游戏数据）
                log("skip rewrite (charset mismatch) " + upstream);
            }
            else if (!text.contains("http://") && !text.contains("https://")
                && !lower.contains("text/html"))
            {
                // 无需改写，也无需重编码
            }
            else
            {
                String rewritten = rewriteUrls(text);
                if (lower.contains("text/html")) rewritten = injectRuffle(rewritten, host);
                body = rewritten.getBytes(cs);
                if (!lower.contains("charset=")) mime = mime + "; charset=" + cs.name().toLowerCase(Locale.ROOT);
            }
        }
        log("<- " + code + " " + body.length + "B [" + mime + "] " + upstream);
        if (code == 200 && "GET".equals(method) && cacheable)
        {
            writeCache(cacheKey, body, mime);
        }
        respondBytes(socket, code, mime, body,
            cacheable ? "public, max-age=3600" : "no-store");
    }

    /** 上游响应（已解压） */
    private static final class Upstream
    {
        int code;
        String contentType;
        byte[] body;
    }

    /**
     * 拉取上游。默认 HttpURLConnection 自带连接池，**成功后不要 disconnect**，
     * 让连接回到 keep-alive 池；否则每个资源都要重新建 TCP 连接（跨网到 7road
     * 单次 TCP 握手 ~100-200ms，启动时上百个请求就是十几秒）。
     * 同时请求 gzip：zhancode.txt 1.5MB、language.txt 200KB 这类文本能压缩一个数量级。
     */
    private Upstream fetchUpstream(String method, String upstream, String host,
                                   Map<String, String> headers) throws IOException
    {
        HttpURLConnection conn = null;
        try
        {
            conn = (HttpURLConnection) new URL(upstream).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept-Encoding", "gzip, deflate");
            String ua = headers.get("user-agent");
            conn.setRequestProperty("User-Agent", ua != null ? ua : activity.browserUserAgent());
            String cookie = cookies.get(host);
            if (cookie != null) conn.setRequestProperty("Cookie", cookie);
            String referer = headers.get("referer");
            if (referer != null) conn.setRequestProperty("Referer", convertLocalUrlToUpstream(referer));
            if ("POST".equals(method))
            {
                conn.setDoOutput(true);
                String ct = headers.getOrDefault("content-type", "application/x-www-form-urlencoded");
                conn.setRequestProperty("Content-Type", ct);
                // body 由调用方读取（本网关暂不代理 POST body，直接空提交）
                conn.getOutputStream().close();
            }

            Upstream up = new Upstream();
            up.code = conn.getResponseCode();
            up.contentType = conn.getContentType();
            String setCookie = conn.getHeaderField("Set-Cookie");
            if (setCookie != null)
            {
                String existing = cookies.get(host);
                String value = setCookie.split(";")[0];
                cookies.put(host, existing == null ? value : existing + "; " + value);
            }
            InputStream is = up.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] raw = readAll(is);
            up.body = decodeContentEncoding(raw, conn.getContentEncoding());
            if (up.body != raw)
            {
                log("gzip " + raw.length + "B -> " + up.body.length + "B " + upstream);
            }
            return up;
        }
        catch (IOException e)
        {
            // 失败时断开，避免坏连接留在池里
            if (conn != null) conn.disconnect();
            throw e;
        }
    }

    private static byte[] readAll(InputStream is) throws IOException
    {
        if (is == null) return new byte[0];
        try
        {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
        finally
        {
            try { is.close(); } catch (IOException ignored) {}
        }
    }

    private static byte[] decodeContentEncoding(byte[] raw, String encoding) throws IOException
    {
        if (raw == null || raw.length == 0 || encoding == null) return raw;
        String e = encoding.toLowerCase(Locale.ROOT);
        if (e.contains("gzip"))
        {
            try (java.util.zip.GZIPInputStream gz =
                     new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw)))
            {
                return readAll(gz);
            }
        }
        if (e.contains("deflate"))
        {
            try (java.util.zip.InflaterInputStream in =
                     new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(raw)))
            {
                return readAll(in);
            }
        }
        return raw;
    }

    /**
     * 归一化缓存 key：去掉每次都会变的缓存击穿参数（rnd/rand/_/t/timestamp）。
     * .swf 再去掉每次登录都变的 user/key/config（SWF 字节与登录态无关，v 才是版本）。
     * 不归一化的话，带 ?rnd= 的静态资源（zhancode.txt、templatealllist.xml、各 SWF）
     * 每次启动都是 cache miss，重复下载几 MB —— 这是黑屏时间的主要来源之一。
     */
    private static String cacheKeyUrl(String url)
    {
        int q = url.indexOf('?');
        if (q < 0) return url;
        String base = url.substring(0, q);
        boolean isSwf = base.toLowerCase(Locale.ROOT).contains(".swf");
        StringBuilder keep = new StringBuilder();
        for (String kv : url.substring(q + 1).split("&"))
        {
            if (kv.isEmpty()) continue;
            int e = kv.indexOf('=');
            String k = (e >= 0 ? kv.substring(0, e) : kv).toLowerCase(Locale.ROOT);
            if (k.equals("rnd") || k.equals("rand") || k.equals("_") || k.equals("t")
                || k.equals("_t") || k.equals("timestamp")) continue;
            if (isSwf && (k.equals("key") || k.equals("user") || k.equals("config"))) continue;
            keep.append('&').append(kv);
        }
        return keep.length() == 0 ? base : base + "?" + keep.substring(1);
    }

    /** 绝对 URL → 本地 /p/ 形式（仅限游戏相关域名） */
    private String rewriteUrls(String text)
    {
        Pattern p = Pattern.compile("(https?)://([A-Za-z0-9.\\-]+(?::\\d+)?)([^\\s\"'<>()]*)");
        Matcher m = p.matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find())
        {
            String hostWithPort = m.group(2);
            String host = hostWithPort.contains(":") ? hostWithPort.substring(0, hostWithPort.indexOf(':')) : hostWithPort;
            if (!isGameHost(host))
            {
                continue;
            }
            sb.append(text, last, m.start());
            sb.append("/p/").append(m.group(1)).append('/').append(hostWithPort);
            String path = m.group(3);
            sb.append(path.isEmpty() ? "/" : path);
            last = m.end();
        }
        sb.append(text.substring(last));
        return sb.toString();
    }

    private String convertLocalUrlToUpstream(String referer)
    {
        int i = referer.indexOf("/p/");
        if (i < 0) return referer;
        String rest = referer.substring(i + 3);
        int s1 = rest.indexOf('/');
        if (s1 <= 0) return referer;
        String scheme = rest.substring(0, s1);
        String rest2 = rest.substring(s1 + 1);
        int s2 = rest2.indexOf('/');
        String host = s2 < 0 ? rest2 : rest2.substring(0, s2);
        String path = s2 < 0 ? "/" : rest2.substring(s2);
        return scheme + "://" + host + path;
    }

    private boolean isGameHost(String host)
    {
        String h = host.toLowerCase(Locale.ROOT);
        for (String suffix : PROXY_HOST_SUFFIXES)
        {
            if (h.equals(suffix) || h.endsWith("." + suffix)) return true;
        }
        return false;
    }

    /** 在游戏页注入 Ruffle 与接管脚本 */
    private String injectRuffle(String html, String pageHost)
    {
        String cfg = "{"
            + "\"publicPath\":\"/__ruffle/\","
            + "\"gameHost\":\"" + gameSocketHost + "\","
            + "\"gamePort\":" + gameSocketPort + ","
            + "\"wsUrl\":\"ws://127.0.0.1:" + port + "/ws-tcp\","
            + "\"pageHost\":\"" + pageHost + "\""
            + "}";
        String tags = "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover\">"
            + "<style>html,body{margin:0;padding:0;background:#000;overflow:hidden;}"
            + "ruffe-player,ruffle-player,canvas{touch-action:none;}</style>"
            + "<script>window.__DDT_CFG=" + cfg + ";</script>"
            + "<script src=\"/__ruffle/ruffle.js?rev=20261205h\"></script>"
            + "<script src=\"/__inject.js?rev=20261205c\"></script>";
        int idx = html.toLowerCase(Locale.ROOT).indexOf("<head");
        if (idx >= 0)
        {
            int end = html.indexOf('>', idx);
            if (end > 0) return html.substring(0, end + 1) + tags + html.substring(end + 1);
        }
        return tags + html;
    }

    // ---------------------------------------------------------------- websocket ↔ tcp

    private void handleWebSocket(Socket client, InputStream in, Map<String, String> headers, String target) throws IOException
    {
        String key = headers.get("sec-websocket-key");
        if (key == null) { respondText(client, 400, "text/plain", "no ws key"); return; }

        String query = target.contains("?") ? target.substring(target.indexOf('?') + 1) : "";
        String host = gameSocketHost;
        int tcpPort = gameSocketPort;
        for (String kv : query.split("&"))
        {
            int e = kv.indexOf('=');
            if (e <= 0) continue;
            String k = kv.substring(0, e);
            String v = java.net.URLDecoder.decode(kv.substring(e + 1), "UTF-8");
            if (k.equals("host")) host = v;
            else if (k.equals("port")) tcpPort = Integer.parseInt(v);
        }
        if (host == null || host.isEmpty() || tcpPort <= 0)
        {
            respondText(client, 400, "text/plain", "no target host/port");
            return;
        }

        // 升级后是长连接：清掉 HTTP 阶段的 30s 读超时
        client.setSoTimeout(0);
        String accept = base64(sha1(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"));
        OutputStream out = client.getOutputStream();
        String resp = "HTTP/1.1 101 Switching Protocols\r\n"
            + "Upgrade: websocket\r\n"
            + "Connection: Upgrade\r\n"
            + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(resp.getBytes("UTF-8"));
        out.flush();

        Socket tcp = new Socket();
        try
        {
            tcp.connect(new InetSocketAddress(host, tcpPort), 15000);
            log("ws-tcp tunnel open -> " + host + ":" + tcpPort);
            final Socket tcpRef = tcp;
            // TCP → WS
            Thread up = new Thread(() ->
            {
                byte[] buf = new byte[16384];
                try
                {
                    InputStream tis = tcpRef.getInputStream();
                    int n;
                    while ((n = tis.read(buf)) > 0)
                    {
                        writeWsFrame(out, buf, n);
                    }
                }
                catch (IOException ignored) {}
                finally { try { client.close(); } catch (IOException ignored) {} }
            }, "ws-tcp-up");
            up.start();

            // WS → TCP
            while (true)
            {
                byte[] payload = readWsPayload(in);
                if (payload == null) break;
                if (payload.length > 0) tcp.getOutputStream().write(payload);
            }
        }
        catch (IOException e)
        {
            log("ws-tcp error: " + e);
        }
        finally
        {
            try { tcp.close(); } catch (IOException ignored) {}
        }
    }

    private static void writeWsFrame(OutputStream out, byte[] data, int len) throws IOException
    {
        out.write(0x82); // FIN + binary
        if (len < 126) out.write(len);
        else if (len < 65536)
        {
            out.write(126);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        }
        else
        {
            out.write(127);
            for (int i = 7; i >= 0; i--) out.write((int) (((long) len >> (8 * i)) & 0xff));
        }
        out.write(data, 0, len);
        out.flush();
    }

    /** 读一个完整消息（合并分片），返回 payload；close/EOF 返回 null */
    private static byte[] readWsPayload(InputStream in) throws IOException
    {
        ByteArrayOutputStream acc = new ByteArrayOutputStream();
        while (true)
        {
            int b0 = in.read();
            if (b0 < 0) return acc.size() > 0 ? acc.toByteArray() : null;
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0f;
            int b1 = in.read();
            if (b1 < 0) return null;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7f;
            if (len == 126)
            {
                len = ((long) in.read() << 8) | in.read();
            }
            else if (len == 127)
            {
                len = 0;
                for (int i = 0; i < 8; i++) len = (len << 8) | in.read();
            }
            byte[] mask = null;
            if (masked)
            {
                mask = new byte[4];
                readFully(in, mask, 4);
            }
            byte[] payload = new byte[(int) len];
            readFully(in, payload, payload.length);
            if (mask != null)
            {
                for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
            }
            if (opcode == 0x8) return null; // close
            if (opcode == 0x9) continue;    // ping（忽略，简化）
            if (opcode == 0xA) continue;    // pong
            acc.write(payload);
            if (fin) return acc.toByteArray();
        }
    }

    /**
     * Flash 的 ByteArray.uncompress("deflate") 实际接受 zlib 包装，而 Ruffle 只认裸 deflate。
     * 对 zlib 流（0x78 9C/0x78 DA/0x78 01）剥掉 2 字节头，让 Ruffle 的裸 inflate 能解。
     */
    private static byte[] deflateCompat(byte[] body)
    {
        if (body == null || body.length < 6) return body;
        int b0 = body[0] & 0xff;
        int b1 = body[1] & 0xff;
        if (b0 == 0x78 && (b1 == 0x9c || b1 == 0xda || b1 == 0x01))
        {
            byte[] out = new byte[body.length - 2];
            System.arraycopy(body, 2, out, 0, out.length);
            return out;
        }
        return body;
    }

    private static boolean isCacheable(String path)
    {
        String p = path.toLowerCase(Locale.ROOT);
        // 注意 path 带查询串时 endsWith(".xml") 会永远为假，必须先剥掉查询串
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        return p.contains(".swf") || p.endsWith(".png") || p.endsWith(".jpg")
            || p.endsWith(".jpeg") || p.endsWith(".gif") || p.endsWith(".mp3")
            || p.endsWith(".flv") || p.endsWith(".xml") || p.endsWith(".txt")
            || p.endsWith(".js") || p.endsWith(".css") || p.endsWith(".json")
            || p.endsWith(".otf") || p.endsWith(".ttf")
            || p.startsWith("/flash/") || p.startsWith("/resource/");
    }

    private static String cacheKeyOf(String url)
    {
        try
        {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(url.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        }
        catch (Exception e)
        {
            return String.valueOf(url.hashCode());
        }
    }

    private byte[] readCache(String key)
    {
        java.io.File f = new java.io.File(cacheDir, key + ".bin");
        if (!f.exists()) return null;
        // 简单过期：12 小时
        if (System.currentTimeMillis() - f.lastModified() > 12L * 3600 * 1000) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f))
        {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length)
            {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return off == buf.length ? buf : null;
        }
        catch (Exception e)
        {
            return null;
        }
    }

    private void writeCache(String key, byte[] body, String mime)
    {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(cacheDir, key + ".bin")))
        {
            out.write(body);
        }
        catch (Exception ignored) {}
        // 原始 Content-Type 单独存一份：缓存命中时按原 mime 回给页面（尤其 XML/txt 的 charset）
        if (mime != null)
        {
            try (java.io.FileOutputStream out =
                     new java.io.FileOutputStream(new java.io.File(cacheDir, key + ".mime")))
            {
                out.write(mime.getBytes("UTF-8"));
            }
            catch (Exception ignored) {}
        }
    }

    private String readCacheMime(String key)
    {
        java.io.File f = new java.io.File(cacheDir, key + ".mime");
        if (!f.exists()) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f))
        {
            byte[] buf = new byte[(int) f.length()];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            return new String(buf, 0, off, "UTF-8");
        }
        catch (Exception e)
        {
            return null;
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String readLine(InputStream in) throws IOException
    {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0)
        {
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
        }
        if (c < 0 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), "ISO-8859-1");
    }

    private static void readFully(InputStream in, byte[] buf, int len) throws IOException
    {
        int off = 0;
        while (off < len)
        {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
    }

    private static void respondText(Socket s, int code, String mime, String body) throws IOException
    {
        respondBytes(s, code, mime, body.getBytes("UTF-8"));
    }

    private static void respondBytes(Socket s, int code, String mime, byte[] body) throws IOException
    {
        respondBytes(s, code, mime, body, "no-store");
    }

    private static void respondBytes(Socket s, int code, String mime, byte[] body,
                                     String cacheControl) throws IOException
    {
        OutputStream out = s.getOutputStream();
        String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : code == 404 ? "Not Found" : "Status") + "\r\n"
            + "Content-Type: " + mime + "\r\n"
            + "Content-Length: " + body.length + "\r\n"
            + "Cache-Control: " + cacheControl + "\r\n"
            + "Access-Control-Allow-Origin: *\r\n"
            + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    private static String decodeStrict(byte[] body, Charset cs)
    {
        try
        {
            java.nio.charset.CharsetDecoder dec = cs.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            return dec.decode(java.nio.ByteBuffer.wrap(body)).toString();
        }
        catch (Exception e)
        {
            return null;
        }
    }

    private static Charset charsetOf(String contentType, byte[] body)
    {
        if (contentType != null)
        {
            Matcher m = Pattern.compile("charset=([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE).matcher(contentType);
            if (m.find())
            {
                try { return Charset.forName(normalizeCharset(m.group(1))); } catch (Exception ignored) {}
            }
        }
        // 嗅探 meta charset（前 4KB）
        String head = new String(body, 0, Math.min(body.length, 4096), Charset.forName("ISO-8859-1")).toLowerCase(Locale.ROOT);
        Matcher m = Pattern.compile("charset=[\"']?([a-z0-9_\\-]+)").matcher(head);
        if (m.find())
        {
            try { return Charset.forName(normalizeCharset(m.group(1))); } catch (Exception ignored) {}
        }
        return Charset.forName("UTF-8");
    }

    private static String normalizeCharset(String cs)
    {
        String c = cs.toLowerCase(Locale.ROOT);
        if (c.equals("gb2312") || c.equals("gbk")) return "GBK";
        if (c.equals("utf8")) return "UTF-8";
        return c;
    }

    static String mimeOf(String path)
    {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html") || p.endsWith(".htm") || p.endsWith(".aspx")) return "text/html; charset=utf-8";
        if (p.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (p.endsWith(".css")) return "text/css; charset=utf-8";
        if (p.endsWith(".xml")) return "application/xml; charset=utf-8";
        if (p.endsWith(".json")) return "application/json; charset=utf-8";
        if (p.endsWith(".swf")) return "application/x-shockwave-flash";
        if (p.endsWith(".wasm")) return "application/wasm";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".gif")) return "image/gif";
        if (p.endsWith(".mp3")) return "audio/mpeg";
        if (p.endsWith(".flv")) return "video/x-flv";
        if (p.endsWith(".txt")) return "text/plain; charset=utf-8";
        if (p.endsWith(".otf")) return "font/otf";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".woff")) return "font/woff";
        if (p.endsWith(".ttf")) return "font/ttf";
        return "application/octet-stream";
    }

    private static byte[] sha1(String s) throws IOException
    {
        try
        {
            return MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"));
        }
        catch (Exception e)
        {
            throw new IOException(e);
        }
    }

    private static String base64(byte[] data)
    {
        return android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP);
    }

    private void log(String msg)
    {
        activity.uiLog("gw", msg);
    }

    public void shutdown()
    {
        running = false;
        try { serverSocket.close(); } catch (IOException ignored) {}
    }
}
