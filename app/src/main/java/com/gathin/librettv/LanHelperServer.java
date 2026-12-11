package com.gathin.librettv;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight HTTP/1.1 LAN helper server backed by {@link ServerSocket}.
 *
 * <p>Allows a phone on the same Wi-Fi network (typically iPhone Safari after scanning a QR code)
 * to push search keywords or instance/live-source settings directly to the TV app.
 */
public final class LanHelperServer {

    public static final int PREFERRED_PORT = 8899;
    private static final int SOCKET_READ_TIMEOUT_MS = 5000;
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_BODY_BYTES = 256 * 1024;

    public interface Callback {
        void onRemoteSearch(String keyword);

        void onRemoteConfig(String sourcesUrls, String url, String alt, String password, String liveUrls);
    }

    /** Initial form values shown on the LAN helper page; password is never echoed back. */
    public static final class Defaults {
        public String sourcesUrls = "";
        public String url = "";
        public String alt = "";
        public String liveUrls = "";
    }

    private final Callback callback;
    private final Defaults defaults;

    private volatile boolean running;
    private ServerSocket serverSocket;
    private ExecutorService workerPool;
    private int boundPort;
    private String cachedUrl = "";
    private String sessionToken = "";

    public LanHelperServer(Callback callback) {
        this(callback, new Defaults());
    }

    public LanHelperServer(Callback callback, Defaults defaults) {
        this.callback = callback;
        this.defaults = copyDefaults(defaults);
    }

    private static Defaults copyDefaults(Defaults src) {
        Defaults dst = new Defaults();
        if (src != null) {
            dst.sourcesUrls = safeString(src.sourcesUrls);
            dst.url = safeString(src.url);
            dst.alt = safeString(src.alt);
            dst.liveUrls = safeString(src.liveUrls);
        }
        return dst;
    }

    private static String safeString(String s) {
        return s == null ? "" : s;
    }

    /**
     * Binds to {@link #PREFERRED_PORT} (falling back to an ephemeral port if occupied), starts the
     * daemon accept thread, and returns the reachable LAN URL.
     */
    public synchronized String start() throws IOException {
        if (running && serverSocket != null && !serverSocket.isClosed()) {
            return cachedUrl;
        }
        ServerSocket ss = bindPreferredOrRandom(PREFERRED_PORT);
        ExecutorService pool = createWorkerPool();

        this.serverSocket = ss;
        this.workerPool = pool;
        this.boundPort = ss.getLocalPort();
        this.sessionToken = generateToken();
        this.cachedUrl = "http://" + findLanIpv4() + ":" + this.boundPort + "/?t=" + this.sessionToken;
        this.running = true;

        Thread acceptThread = new Thread(() -> acceptLoop(ss, pool), "ltv-lan-helper");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return this.cachedUrl;
    }

    public synchronized String token() {
        return sessionToken;
    }

    public synchronized String url() {
        return cachedUrl;
    }

    public synchronized int port() {
        return boundPort;
    }

    public synchronized void stop() {
        running = false;
        closeQuietly(serverSocket);
        serverSocket = null;
        boundPort = 0;
        cachedUrl = "";
        sessionToken = "";
        if (workerPool != null) {
            workerPool.shutdownNow();
            workerPool = null;
        }
    }

    private static String generateToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static ServerSocket bindPreferredOrRandom(int preferredPort) throws IOException {
        ServerSocket ss = new ServerSocket();
        try {
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(preferredPort));
            return ss;
        } catch (IOException ignored) {
            closeQuietly(ss);
            ServerSocket fallback = new ServerSocket();
            fallback.setReuseAddress(true);
            fallback.bind(new InetSocketAddress(0));
            return fallback;
        }
    }

    private static ExecutorService createWorkerPool() {
        AtomicInteger seq = new AtomicInteger(1);
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "ltv-lan-worker-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                0, 16, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(32), factory);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private void acceptLoop(ServerSocket ss, ExecutorService pool) {
        while (running && !ss.isClosed()) {
            Socket client;
            try {
                client = ss.accept();
            } catch (IOException e) {
                break;
            }
            if (!running) {
                closeQuietly(client);
                break;
            }
            try {
                pool.execute(() -> handleClient(client));
            } catch (RejectedExecutionException ignored) {
                closeQuietly(client);
            }
        }
    }

    private void handleClient(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 8192);
            OutputStream out = socket.getOutputStream();

            String rawHeader = readHeaderBlock(in);
            if (rawHeader == null || rawHeader.isEmpty()) {
                return;
            }

            String[] lines = rawHeader.split("\\r?\\n");
            if (lines.length == 0) {
                sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"bad request\"}");
                return;
            }

            String[] reqLine = lines[0].trim().split("\\s+");
            if (reqLine.length < 2) {
                sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"bad request line\"}");
                return;
            }
            String method = reqLine[0].toUpperCase(Locale.ROOT);
            String rawTarget = reqLine[1];
            String path = stripQuery(rawTarget);
            String queryToken = extractQueryParam(rawTarget, "t");

            Map<String, String> headers = parseHeaders(lines);
            int contentLength = 0;
            String clHeader = headers.get("content-length");
            if (clHeader != null) {
                long parsed;
                try {
                    parsed = Long.parseLong(clHeader);
                } catch (NumberFormatException e) {
                    sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"invalid content-length\"}");
                    return;
                }
                if (parsed < 0) {
                    sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"invalid content-length\"}");
                    return;
                }
                if (parsed > MAX_BODY_BYTES) {
                    sendJson(out, 413, "Payload Too Large", "{\"ok\":false,\"error\":\"payload too large\"}");
                    return;
                }
                contentLength = (int) parsed;
            }

            byte[] bodyBytes = contentLength > 0 ? readExact(in, contentLength) : new byte[0];
            route(method, path, queryToken, headers, bodyBytes, out);
        } catch (HeaderTooLargeException e) {
            // Best-effort error response is omitted if stream is already dirty/closed.
        } catch (SocketTimeoutException | EOFException ignored) {
            // Client timed out or closed early.
        } catch (IOException ignored) {
            // Connection reset or socket closed during shutdown.
        }
    }

    private synchronized boolean isValidToken(String candidate) {
        if (sessionToken == null || sessionToken.isEmpty() || candidate == null || candidate.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                sessionToken.getBytes(StandardCharsets.UTF_8),
                candidate.getBytes(StandardCharsets.UTF_8));
    }

    private void route(String method, String path, String queryToken, Map<String, String> headers,
                       byte[] bodyBytes, OutputStream out) throws IOException {
        if ("GET".equals(method) && "/".equals(path)) {
            if (!isValidToken(queryToken)) {
                byte[] denied = buildForbiddenHtml().getBytes(StandardCharsets.UTF_8);
                sendResponse(out, 403, "Forbidden", "text/html; charset=utf-8", denied);
                return;
            }
            byte[] html = buildHtmlPage().getBytes(StandardCharsets.UTF_8);
            sendResponse(out, 200, "OK", "text/html; charset=utf-8", html);
            return;
        }
        String reqToken = headers != null ? headers.get("x-helper-token") : null;
        if (reqToken == null || reqToken.isEmpty()) {
            reqToken = queryToken;
        }
        if ("POST".equals(method) && "/api/search".equals(path)) {
            if (!isValidToken(reqToken)) {
                sendJson(out, 403, "Forbidden", "{\"ok\":false,\"error\":\"unauthorized\"}");
                return;
            }
            handleSearch(bodyBytes, out);
            return;
        }
        if ("POST".equals(method) && "/api/config".equals(path)) {
            if (!isValidToken(reqToken)) {
                sendJson(out, 403, "Forbidden", "{\"ok\":false,\"error\":\"unauthorized\"}");
                return;
            }
            handleConfig(bodyBytes, out);
            return;
        }
        sendJson(out, 404, "Not Found", "{\"ok\":false,\"error\":\"not found\"}");
    }

    private static String extractQueryParam(String target, String key) {
        int q = target.indexOf('?');
        if (q < 0) {
            return "";
        }
        int hash = target.indexOf('#', q);
        String query = hash >= 0 ? target.substring(q + 1, hash) : target.substring(q + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = pair.substring(0, eq);
            if (key.equals(k)) {
                try {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return pair.substring(eq + 1);
                }
            }
        }
        return "";
    }

    private static String buildForbiddenHtml() {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>访问受限</title></head>"
                + "<body style=\"background:#0d1117;color:#f0f6fc;font-family:sans-serif;padding:24px\">"
                + "<h2>访问被拒绝</h2><p>请使用手机重新扫描电视屏幕上的最新二维码。</p>"
                + "</body></html>";
    }

    private void handleSearch(byte[] bodyBytes, OutputStream out) throws IOException {
        if (bodyBytes.length == 0) {
            sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"empty body\"}");
            return;
        }
        JSONObject obj;
        try {
            obj = new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8));
        } catch (JSONException e) {
            sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"invalid json\"}");
            return;
        }
        String keyword = jsonString(obj, "q").trim();
        if (keyword.isEmpty()) {
            sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"missing q\"}");
            return;
        }
        try {
            if (callback != null) {
                callback.onRemoteSearch(keyword);
            }
        } catch (RuntimeException e) {
            sendJson(out, 500, "Internal Server Error", "{\"ok\":false,\"error\":\"callback failed\"}");
            return;
        }
        sendJson(out, 200, "OK", "{\"ok\":true}");
    }

    private void handleConfig(byte[] bodyBytes, OutputStream out) throws IOException {
        if (bodyBytes.length == 0) {
            sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"empty body\"}");
            return;
        }
        JSONObject obj;
        try {
            obj = new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8));
        } catch (JSONException e) {
            sendJson(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"invalid json\"}");
            return;
        }
        String sourcesUrls = jsonString(obj, "sourcesUrls").trim();
        String url = jsonString(obj, "url").trim();
        String alt = jsonString(obj, "alt").trim();
        String password = jsonString(obj, "password");
        String liveUrls = jsonString(obj, "liveUrls").trim();
        try {
            if (callback != null) {
                callback.onRemoteConfig(sourcesUrls, url, alt, password, liveUrls);
            }
        } catch (RuntimeException e) {
            sendJson(out, 500, "Internal Server Error", "{\"ok\":false,\"error\":\"callback failed\"}");
            return;
        }
        sendJson(out, 200, "OK", "{\"ok\":true}");
    }

    private static String jsonString(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return "";
        }
        Object val = obj.opt(key);
        return val == null ? "" : String.valueOf(val);
    }

    private static String stripQuery(String target) {
        int q = target.indexOf('?');
        if (q >= 0) {
            target = target.substring(0, q);
        }
        int hash = target.indexOf('#');
        if (hash >= 0) {
            target = target.substring(0, hash);
        }
        return target;
    }

    private static Map<String, String> parseHeaders(String[] lines) {
        Map<String, String> map = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line == null || line.isEmpty()) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            map.put(key, value);
        }
        return map;
    }

    private static String readHeaderBlock(InputStream in) throws IOException, HeaderTooLargeException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
        int state = 0; // tracks \r\n\r\n or \n\n boundary
        int b;
        while ((b = in.read()) != -1) {
            buf.write(b);
            if (buf.size() > MAX_HEADER_BYTES) {
                throw new HeaderTooLargeException();
            }
            if (b == '\r') {
                if (state == 0 || state == 2) {
                    state++;
                } else {
                    state = 1;
                }
            } else if (b == '\n') {
                if (state == 1) {
                    state = 2;
                } else if (state == 3) {
                    break;
                } else if (state == 2) {
                    // Accepts LF-only \n\n boundary as well.
                    break;
                } else {
                    state = 2;
                }
            } else {
                state = 0;
            }
        }
        if (buf.size() == 0) {
            return null;
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readExact(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int n = in.read(data, offset, length - offset);
            if (n < 0) {
                throw new EOFException("Unexpected EOF while reading request body");
            }
            offset += n;
        }
        return data;
    }

    private static void sendJson(OutputStream out, int code, String reason, String json) throws IOException {
        sendResponse(out, code, reason, "application/json; charset=utf-8",
                json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendResponse(OutputStream out, int code, String reason, String contentType,
                                     byte[] body) throws IOException {
        String header = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n"
                + "Cache-Control: no-store\r\n"
                + "\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    /**
     * Finds a reachable LAN IPv4 address from active non-loopback, non-point-to-point interfaces,
     * preferring site-local addresses and falling back to {@code 127.0.0.1}.
     */
    static String findLanIpv4() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null) {
                    continue;
                }
                try {
                    if (!nif.isUp() || nif.isLoopback() || nif.isPointToPoint()) {
                        continue;
                    }
                } catch (SocketException ignored) {
                    continue;
                }
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) {
                        continue;
                    }
                    String host = addr.getHostAddress();
                    if (addr.isSiteLocalAddress()) {
                        return host;
                    }
                    if (fallback == null) {
                        fallback = host;
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall through to fallback.
        }
        return fallback != null ? fallback : "127.0.0.1";
    }

    private String buildHtmlPage() {
        return "<!doctype html>\n"
                + "<html lang=\"zh-CN\">\n"
                + "<head>\n"
                + "<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,viewport-fit=cover\">\n"
                + "<meta name=\"color-scheme\" content=\"dark\">\n"
                + "<title>LibreTV 电视助手</title>\n"
                + "<style>\n"
                + "*{box-sizing:border-box}\n"
                + "body{margin:0;padding:16px 14px 36px;background:#0d1117;color:#f0f6fc;"
                + "font-family:-apple-system,BlinkMacSystemFont,\"PingFang SC\",\"Helvetica Neue\",sans-serif;"
                + "-webkit-text-size-adjust:100%}\n"
                + ".wrap{max-width:540px;margin:0 auto;display:flex;flex-direction:column;gap:16px}\n"
                + "h1{margin:4px 0 0;font-size:22px;font-weight:700}\n"
                + ".sub{margin:4px 0 0;font-size:13px;color:#8b949e}\n"
                + ".card{background:#161b22;border:1px solid #30363d;border-radius:16px;padding:18px}\n"
                + ".card h2{margin:0 0 12px;font-size:17px;font-weight:600}\n"
                + "label{display:block;margin:12px 0 6px;font-size:14px;color:#c9d1d9}\n"
                + "input,textarea{width:100%;padding:12px 14px;border-radius:12px;border:1px solid #30363d;"
                + "background:#0d1117;color:#f0f6fc;font-size:16px;outline:none;font-family:inherit}\n"
                + "input:focus,textarea:focus{border-color:#2f81f7}\n"
                + "textarea{resize:vertical;min-height:96px;line-height:1.45}\n"
                + "button{margin-top:14px;width:100%;min-height:48px;border:none;border-radius:12px;"
                + "background:#2f81f7;color:#fff;font-size:17px;font-weight:600;cursor:pointer;"
                + "-webkit-tap-highlight-color:transparent}\n"
                + "button:active{opacity:.85}\n"
                + "button:disabled{opacity:.55;cursor:not-allowed}\n"
                + ".msg{margin-top:10px;min-height:20px;font-size:14px;line-height:1.4}\n"
                + ".ok{color:#3fb950}\n"
                + ".err{color:#f85149}\n"
                + "</style>\n"
                + "</head>\n"
                + "<body>\n"
                + "<div class=\"wrap\">\n"
                + "<div><h1>LibreTV 电视助手</h1><p class=\"sub\">同局域网快速推送搜片与配置</p></div>\n"
                + "<section class=\"card\">\n"
                + "<h2>推送搜片到电视</h2>\n"
                + "<form id=\"searchForm\">\n"
                + "<label for=\"q\">片名 / 关键词</label>\n"
                + "<input id=\"q\" name=\"q\" type=\"search\" placeholder=\"输入想看的影片名称\" autocomplete=\"off\" required>\n"
                + "<button id=\"searchBtn\" type=\"submit\">推送搜片</button>\n"
                + "<div id=\"searchMsg\" class=\"msg\"></div>\n"
                + "</form>\n"
                + "</section>\n"
                + "<section class=\"card\">\n"
                + "<h2>推送实例与直播源配置</h2>\n"
                + "<form id=\"configForm\">\n"
                + "<label for=\"sourcesUrls\">源清单地址</label>\n"
                + "<input id=\"sourcesUrls\" name=\"sourcesUrls\" type=\"text\" value=\"" + escapeHtml(defaults.sourcesUrls) + "\" placeholder=\"例如 https://example.com/tv-sources.json\" autocomplete=\"off\">\n"
                + "<label for=\"url\">实例外网地址</label>\n"
                + "<input id=\"url\" name=\"url\" type=\"url\" value=\"" + escapeHtml(defaults.url) + "\" placeholder=\"https://...\" autocomplete=\"off\">\n"
                + "<label for=\"alt\">实例局域网地址</label>\n"
                + "<input id=\"alt\" name=\"alt\" type=\"url\" value=\"" + escapeHtml(defaults.alt) + "\" placeholder=\"http://192.168.x.x:8080\" autocomplete=\"off\">\n"
                + "<label for=\"password\">访问密码</label>\n"
                + "<input id=\"password\" name=\"password\" type=\"password\" value=\"\" placeholder=\"留空表示不修改密码\" autocomplete=\"new-password\">\n"
                + "<label for=\"liveUrls\">自定义 M3U 直播源地址</label>\n"
                + "<textarea id=\"liveUrls\" name=\"liveUrls\" rows=\"4\" placeholder=\"支持多个地址，使用逗号或换行分隔\">" + escapeHtml(defaults.liveUrls) + "</textarea>\n"
                + "<button id=\"configBtn\" type=\"submit\">推送配置到电视</button>\n"
                + "<div id=\"configMsg\" class=\"msg\"></div>\n"
                + "</form>\n"
                + "</section>\n"
                + "</div>\n"
                + "<script>\n"
                + "var HELPER_TOKEN = " + JSONObject.quote(token()) + ";\n"
                + "function setMsg(el, text, ok) {\n"
                + "  el.textContent = text;\n"
                + "  el.className = 'msg ' + (ok ? 'ok' : 'err');\n"
                + "}\n"
                + "document.getElementById('searchForm').addEventListener('submit', async function(e) {\n"
                + "  e.preventDefault();\n"
                + "  var q = document.getElementById('q').value.trim();\n"
                + "  var btn = document.getElementById('searchBtn');\n"
                + "  var msg = document.getElementById('searchMsg');\n"
                + "  if (!q) { setMsg(msg, '请输入搜索关键词', false); return; }\n"
                + "  btn.disabled = true;\n"
                + "  try {\n"
                + "    var res = await fetch('/api/search', {\n"
                + "      method: 'POST',\n"
                + "      headers: {'Content-Type': 'application/json', 'X-Helper-Token': HELPER_TOKEN},\n"
                + "      body: JSON.stringify({q: q})\n"
                + "    });\n"
                + "    var data = await res.json().catch(function(){ return {}; });\n"
                + "    if (res.ok && data.ok) {\n"
                + "      setMsg(msg, '已推送搜片：「' + q + '」', true);\n"
                + "    } else {\n"
                + "      setMsg(msg, data.error || ('推送失败 (' + res.status + ')'), false);\n"
                + "    }\n"
                + "  } catch (err) {\n"
                + "    setMsg(msg, '网络请求失败，请确认与电视在同一局域网', false);\n"
                + "  } finally {\n"
                + "    btn.disabled = false;\n"
                + "  }\n"
                + "});\n"
                + "document.getElementById('configForm').addEventListener('submit', async function(e) {\n"
                + "  e.preventDefault();\n"
                + "  var btn = document.getElementById('configBtn');\n"
                + "  var msg = document.getElementById('configMsg');\n"
                + "  var payload = {\n"
                + "    sourcesUrls: document.getElementById('sourcesUrls').value,\n"
                + "    url: document.getElementById('url').value,\n"
                + "    alt: document.getElementById('alt').value,\n"
                + "    password: document.getElementById('password').value,\n"
                + "    liveUrls: document.getElementById('liveUrls').value\n"
                + "  };\n"
                + "  btn.disabled = true;\n"
                + "  try {\n"
                + "    var res = await fetch('/api/config', {\n"
                + "      method: 'POST',\n"
                + "      headers: {'Content-Type': 'application/json', 'X-Helper-Token': HELPER_TOKEN},\n"
                + "      body: JSON.stringify(payload)\n"
                + "    });\n"
                + "    var data = await res.json().catch(function(){ return {}; });\n"
                + "    if (res.ok && data.ok) {\n"
                + "      document.getElementById('password').value = '';\n"
                + "      setMsg(msg, '配置已推送到电视', true);\n"
                + "    } else {\n"
                + "      setMsg(msg, data.error || ('推送失败 (' + res.status + ')'), false);\n"
                + "    }\n"
                + "  } catch (err) {\n"
                + "    setMsg(msg, '网络请求失败，请确认与电视在同一局域网', false);\n"
                + "  } finally {\n"
                + "    btn.disabled = false;\n"
                + "  }\n"
                + "});\n"
                + "</script>\n"
                + "</body>\n"
                + "</html>\n";
    }

    private static String escapeHtml(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&#39;");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }

    private static void closeQuietly(ServerSocket ss) {
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static final class HeaderTooLargeException extends Exception {
    }
}
