package com.gathin.librettv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * The user's own LibreTV instance.
 *
 * <p>It does three things: it hands out the collector list (the public {@code /tv-sources.json}
 * the gateway in front of the instance publishes, falling back to the instance's own
 * {@code /api/status} when there is no such file), it logs in so the data APIs accept the session
 * cookie, and — when the proxy switch is on — it becomes the hop every collector request takes
 * ({@code /api/proxy?url=}). A collector the TV cannot reach itself is then fetched by the NAS.
 *
 * <p>Nothing here touches the Android framework: persistence goes through {@link Store}, so the
 * whole class can also run on a plain JVM.
 */
public final class Server {

    /** Where the instance lives when nothing has been configured yet (injected via BuildConfig). */
    public static volatile String DEFAULT_URL = "";
    /** The same instance on the home LAN (injected via BuildConfig). */
    public static volatile String DEFAULT_ALT = "";
    /**
     * The instance's password (injected via BuildConfig from local.properties).
     *
     * <p>When left blank, the app prompts on first launch and keeps the password only in private storage.
     */
    public static volatile String DEFAULT_PASSWORD = "";
    /** Where the collector list is published, tried in this order (injected via BuildConfig). */
    public static volatile String DEFAULT_SOURCES_URLS = "";

    /** Persistence the instance settings and the session live in. */
    public interface Store {
        String get(String key, String def);

        void put(String key, String value);
    }

    /** Told when the instance reports that a login is needed or that it has no password set. */
    public interface Listener {
        void onAuthNeeded();

        void onNoPassword();
    }

    public static final String K_URL = "server_url";
    public static final String K_ALT = "server_url_alt";
    public static final String K_URLS_CUSTOM = "server_urls_custom";
    public static final String K_ACTIVE_BASE = "server_active_base";
    public static final String K_SOURCES_URLS = "sources_urls";
    public static final String K_ACTIVE_SOURCES = "sources_active_url";
    public static final String K_PASSWORD = "server_password";
    public static final String K_NO_LOGIN = "server_no_login";
    public static final String K_COOKIE = "server_cookie";
    public static final String K_PROXY = "server_via_proxy";
    public static final String K_PLAY_PROXY = "server_play_fallback";
    public static final String K_PLAY_ALWAYS = "server_play_always";
    public static final String K_MERGE = "server_merge_builtin";
    public static final String K_TRUST = "server_trust_cert";
    public static final String K_REMOTE = "remote_sources";
    public static final String K_LIVE_REMOTE = "remote_live_sources";
    public static final String K_LIVE_CUSTOM = "custom_live_sources";
    public static final String K_SOURCES_ETAG = "sources_etag";
    public static final String K_SOURCES_ETAG_URL = "sources_etag_url";
    public static final String K_SOURCES_SYNCED_AT = "sources_synced_at";
    public static final String K_SOURCES_STALE_MIN = "sources_stale_min";
    public static final String K_SOURCES_META = "sources_meta";

    private static final int CONNECT_MS = 5000;
    private static final int READ_MS = 15000;
    /** The instance itself waits up to 8 s per attempt and retries once, so it needs more room. */
    private static final int PROXY_READ_MS = 25000;
    private static final int DIRECT_MS = 12000;
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    private static final Object LOGIN_LOCK = new Object();
    private static final Object SSL_LOCK = new Object();
    private static volatile javax.net.ssl.SSLSocketFactory trustSocketFactory;
    private static volatile javax.net.ssl.HostnameVerifier trustHostnameVerifier;

    private static Store store;
    private static Listener listener;
    private static volatile boolean authNeeded;
    private static volatile boolean noPassword;

    private Server() {
    }

    /** One HTTP answer, body already read. */
    public static final class Resp {
        public int code;
        public String body = "";
        /** The undecoded body, for the callers that asked for something that is not text. */
        public byte[] raw = new byte[0];
        /** Set when the request never got an answer at all. */
        public String error;
        public Map<String, List<String>> headers;

        public boolean ok() {
            return error == null && code >= 200 && code < 300;
        }
    }

    /** What a source sync came back with. */
    public static final class Sync {
        public boolean ok;
        public boolean notModified;
        public String message = "";
        /** The instance's version, when the list told us. */
        public String version = "";
        public boolean passwordRequired;
        /** Set when the instance answered but wants a login before the subscriptions can be read. */
        public boolean authNeeded;
        /** Which address the list came from, empty when it came from the instance's status. */
        public String listUrl = "";
        public final List<Sources.Source> sources = new ArrayList<>();
        public final List<LiveSources.LiveSource> liveList = new ArrayList<>();
        public int fromEnv;
        public int fromSubscriptions;
        public int subscriptionsFailed;
        /** Live sources carried by the list. */
        public int liveSources;
    }

    public static synchronized void setDefaults(String url, String alt, String password, String sourcesUrls) {
        DEFAULT_URL = url == null ? "" : url;
        DEFAULT_ALT = alt == null ? "" : alt;
        DEFAULT_PASSWORD = password == null ? "" : password;
        DEFAULT_SOURCES_URLS = sourcesUrls == null ? "" : sourcesUrls;
    }

    public static synchronized void init(Store s) {
        if (store == null) {
            store = s;
        }
    }

    /** Replaces the store and clears transient flags so JVM unit tests run in isolation. */
    static synchronized void resetForTest(Store s) {
        store = s;
        authNeeded = false;
        noPassword = false;
        listener = null;
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    private static String str(String key, String def) {
        if (store == null) {
            return def;
        }
        String v = store.get(key, def);
        return v == null ? def : v;
    }

    private static void put(String key, String value) {
        if (store != null) {
            store.put(key, value);
        }
    }

    private static String trimUrl(String raw) {
        String v = raw == null ? "" : raw.trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    public static String url() {
        return trimUrl(str(K_URL, DEFAULT_URL));
    }

    /** The LAN address of the same instance, empty when it has none. */
    public static String altUrl() {
        return trimUrl(str(K_ALT, DEFAULT_ALT));
    }

    /** The addresses the collector list is read from, in the order they are tried. */
    public static List<String> sourcesUrls() {
        List<String> out = new ArrayList<>();
        for (String u : sourcesUrlsRaw().split(",")) {
            u = u.trim();
            if (!u.isEmpty() && !out.contains(u)) {
                out.add(u);
            }
        }
        // The address that answered last goes first, so a TV that is away from home does not wait
        // for the LAN ones to time out on every start.
        String active = str(K_ACTIVE_SOURCES, "");
        if (out.contains(active)) {
            out.remove(active);
            out.add(0, active);
        }
        return out;
    }

    /** The list as it was typed into the settings dialog, without the "last one that worked" order. */
    public static String sourcesUrlsRaw() {
        return str(K_SOURCES_URLS, DEFAULT_SOURCES_URLS);
    }

    public static void setSourcesUrls(String raw) {
        put(K_SOURCES_URLS, raw == null ? "" : raw.trim());
        put(K_ACTIVE_SOURCES, "");
        put(K_SOURCES_ETAG, "");
        put(K_SOURCES_ETAG_URL, "");
        put(K_SOURCES_SYNCED_AT, "");
        put(K_SOURCES_STALE_MIN, "");
        put(K_SOURCES_META, "");
    }

    public static String customLiveUrlsRaw() {
        return str(K_LIVE_CUSTOM, "");
    }

    public static void setCustomLiveUrls(String raw) {
        put(K_LIVE_CUSTOM, raw == null ? "" : raw.trim());
    }

    /** Called from the settings dialog: from here on the list no longer overrides the addresses. */
    public static void setUrls(String url, String alt) {
        put(K_URL, trimUrl(url));
        put(K_ALT, trimUrl(alt));
        put(K_URLS_CUSTOM, "1");
        put(K_ACTIVE_BASE, "");
    }

    public static String password() {
        if ("1".equals(str(K_NO_LOGIN, ""))) {
            return "";
        }
        return str(K_PASSWORD, DEFAULT_PASSWORD);
    }

    public static void setPassword(String p) {
        put(K_PASSWORD, p == null ? "" : p);
        put(K_NO_LOGIN, "");
    }

    public static String cookie() {
        return str(K_COOKIE, "");
    }

    public static boolean loggedIn() {
        return !cookie().isEmpty();
    }

    /** Logs in with the configured password when there is no session yet. */
    public static boolean ensureLogin() {
        if (loggedIn()) {
            return true;
        }
        synchronized (LOGIN_LOCK) {
            if (loggedIn()) {
                return true;
            }
            String pwd = password();
            return pwd.isEmpty() || login(pwd);
        }
    }

    public static boolean viaProxy() {
        return "1".equals(str(K_PROXY, "1"));
    }

    public static void setViaProxy(boolean on) {
        put(K_PROXY, on ? "1" : "0");
    }

    /** Whether a stream that fails to play directly is tried again through the instance. */
    public static boolean playFallback() {
        return "1".equals(str(K_PLAY_PROXY, "1"));
    }

    public static void setPlayFallback(boolean on) {
        put(K_PLAY_PROXY, on ? "1" : "0");
    }

    /** Whether every stream goes through the instance from the start, reachable CDN or not. */
    public static boolean playAlways() {
        return "1".equals(str(K_PLAY_ALWAYS, "0"));
    }

    public static void setPlayAlways(boolean on) {
        put(K_PLAY_ALWAYS, on ? "1" : "0");
    }

    /** The instance's address for one collector or stream URL, or null when it cannot be built. */
    public static String proxyUrl(String target) {
        return proxyUrlForBase(activeBase(), target);
    }

    /** Builds a proxy URL targeting one specific instance base. */
    public static String proxyUrlForBase(String base, String target) {
        String cleanBase = trimUrl(base);
        if (cleanBase.isEmpty() || target == null || target.isEmpty()) {
            return null;
        }
        try {
            return cleanBase + "/api/proxy?url=" + URLEncoder.encode(target, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /** Ordered list of candidate proxy URLs across active, LAN, and WAN instance bases. */
    public static List<String> proxyUrls(String target) {
        List<String> out = new ArrayList<>();
        for (String base : bases()) {
            String proxied = proxyUrlForBase(base, target);
            if (proxied != null && !out.contains(proxied)) {
                out.add(proxied);
            }
        }
        return out;
    }

    public static boolean mergeBuiltin() {
        return "1".equals(str(K_MERGE, "0"));
    }

    public static void setMergeBuiltin(boolean on) {
        put(K_MERGE, on ? "1" : "0");
    }

    /**
     * Whether the instance's certificate is accepted even when it is not trusted. Off by default;
     * a self-signed certificate on a home NAS is the case it exists for, and it only ever applies
     * to the instance itself, never to the collectors.
     */
    public static boolean trustCert() {
        return "1".equals(str(K_TRUST, "0"));
    }

    public static void setTrustCert(boolean on) {
        put(K_TRUST, on ? "1" : "0");
    }

    /** Lazily creates and caches a trust-all SSLSocketFactory for self-signed instance certs. */
    public static javax.net.ssl.SSLSocketFactory trustAllSocketFactory() {
        javax.net.ssl.SSLSocketFactory sf = trustSocketFactory;
        if (sf != null) {
            return sf;
        }
        synchronized (SSL_LOCK) {
            if (trustSocketFactory == null) {
                try {
                    javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
                    ctx.init(null, new javax.net.ssl.TrustManager[]{
                            new javax.net.ssl.X509TrustManager() {
                                @Override
                                public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {
                                }

                                @Override
                                public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {
                                }

                                @Override
                                public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                                    return new java.security.cert.X509Certificate[0];
                                }
                            }
                    }, new java.security.SecureRandom());
                    trustSocketFactory = ctx.getSocketFactory();
                } catch (Exception ignored) {
                    // Falls back to the platform's own trust rules.
                }
            }
            return trustSocketFactory;
        }
    }

    /** Lazily creates and caches a permissive HostnameVerifier for self-signed instance certs. */
    public static javax.net.ssl.HostnameVerifier trustAllHostnameVerifier() {
        javax.net.ssl.HostnameVerifier hv = trustHostnameVerifier;
        if (hv != null) {
            return hv;
        }
        synchronized (SSL_LOCK) {
            if (trustHostnameVerifier == null) {
                trustHostnameVerifier = (hostname, session) -> true;
            }
            return trustHostnameVerifier;
        }
    }

    private static HttpURLConnection openInstance(String spec) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(spec).openConnection();
        if (trustCert() && c instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.SSLSocketFactory sf = trustAllSocketFactory();
            if (sf != null) {
                javax.net.ssl.HttpsURLConnection https = (javax.net.ssl.HttpsURLConnection) c;
                https.setSSLSocketFactory(sf);
                https.setHostnameVerifier(trustAllHostnameVerifier());
            }
        }
        return c;
    }

    public static boolean authNeeded() {
        return authNeeded;
    }

    public static boolean noPassword() {
        return noPassword;
    }

    /** The base that answered last, or the preferred one when nothing has answered yet. */
    public static String activeBase() {
        List<String> candidates = bases();
        return candidates.isEmpty() ? url() : candidates.get(0);
    }

    /** Candidate instance bases ordered by last active, LAN, then WAN. */
    public static List<String> baseCandidates() {
        return java.util.Collections.unmodifiableList(bases());
    }

    /** Remembers {@code base} as active when it matches a configured LAN or WAN base. */
    public static void markActiveBase(String base) {
        String clean = trimUrl(base);
        if (!clean.isEmpty() && (clean.equals(url()) || clean.equals(altUrl()))) {
            put(K_ACTIVE_BASE, clean);
        }
    }

    private static List<String> bases() {
        String a = url();
        String b = altUrl();
        List<String> out = new ArrayList<>();
        String active = str(K_ACTIVE_BASE, "");
        if (!active.isEmpty() && (active.equals(a) || active.equals(b))) {
            out.add(active);
        }
        // The LAN address is the cheaper and more reliable hop, so it goes first.
        if (!b.isEmpty() && !out.contains(b)) {
            out.add(b);
        }
        if (!a.isEmpty() && !out.contains(a)) {
            out.add(a);
        }
        return out;
    }

    // ------------------------------------------------------------------ instance

    public static Resp get(String path) {
        return call(path, "GET", null, "*/*", true, null);
    }

    public static Resp post(String path, String json) {
        return call(path, "POST", json, "application/json", false, null);
    }

    /** Authenticated POST that transparently re-authenticates once when a 401 is returned. */
    public static Resp postAuthed(String path, String json) {
        return call(path, "POST", json, "application/json", true, null);
    }

    private static Resp call(String path, String method, String json, String accept, boolean retryAuth) {
        return call(path, method, json, accept, retryAuth, null);
    }

    private static Resp call(String path, String method, String json, String accept,
                             boolean retryAuth, String referer) {
        Resp last = null;
        for (String base : bases()) {
            try {
                String sentCookie = cookie();
                Resp r = once(base, path, method, json, accept, PROXY_READ_MS, referer);
                put(K_ACTIVE_BASE, base);
                if (r.code == 401) {
                    authNeeded = true;
                    if (retryAuth && reloginIfNeeded(sentCookie)) {
                        return call(path, method, json, accept, false, referer);
                    }
                    notifyAuth();
                } else if (r.code == 503 && isDataPath(path)) {
                    noPassword = true;
                    Listener l = listener;
                    if (l != null) {
                        l.onNoPassword();
                    }
                }
                return r;
            } catch (IOException e) {
                last = new Resp();
                last.error = describe(e);
            }
        }
        if (last == null) {
            last = new Resp();
            last.error = "没有配置实例地址";
        }
        return last;
    }

    private static boolean reloginIfNeeded(String sentCookie) {
        synchronized (LOGIN_LOCK) {
            String nowCookie = cookie();
            if (!nowCookie.isEmpty() && !nowCookie.equals(sentCookie)) {
                return true;
            }
            String pwd = password();
            return !pwd.isEmpty() && login(pwd);
        }
    }

    /** The guard answers 503 on these when the instance runs without PASSWORD. */
    private static boolean isDataPath(String path) {
        return !path.startsWith("/api/status") && !path.startsWith("/api/auth");
    }

    private static void notifyAuth() {
        Listener l = listener;
        if (l != null) {
            l.onAuthNeeded();
        }
    }

    private static Resp once(String base, String path, String method, String json, String accept,
                             int readMs, String referer) throws IOException {
        HttpURLConnection c = openInstance(base + path);
        try {
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(readMs);
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", Api.UA);
            c.setRequestProperty("Accept", accept);
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (referer != null && !referer.isEmpty()) {
                c.setRequestProperty("Referer", referer);
            }
            String cookie = cookie();
            if (!cookie.isEmpty()) {
                c.setRequestProperty("Cookie", cookie);
            }
            if (json != null) {
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body);
                }
            }
            Resp r = new Resp();
            r.code = c.getResponseCode();
            r.headers = c.getHeaderFields();
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                r.raw = readBytes(in, c.getContentEncoding());
                r.body = new String(r.raw, StandardCharsets.UTF_8);
            }
            return r;
        } finally {
            c.disconnect();
        }
    }

    /** Logs in with {@code pwd}; the session cookie is kept for every later call. */
    public static boolean login(String pwd) {
        synchronized (LOGIN_LOCK) {
            setPassword(pwd);
            Resp r = call("/api/auth", "POST", "{\"password\":" + JSONObject.quote(pwd == null ? "" : pwd) + "}",
                    "application/json", false, null);
            if (r.code != 200) {
                put(K_COOKIE, "");
                return false;
            }
            String cookie = sessionCookie(r.headers);
            if (cookie.isEmpty()) {
                return false;
            }
            put(K_COOKIE, cookie);
            authNeeded = false;
            return true;
        }
    }

    public static void logout() {
        put(K_COOKIE, "");
        // The built-in default would log straight back in, so "clear" has to switch it off too.
        put(K_NO_LOGIN, "1");
    }

    private static String sessionCookie(Map<String, List<String>> headers) {
        if (headers == null) {
            return "";
        }
        String fallback = "";
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() == null || !"set-cookie".equalsIgnoreCase(e.getKey()) || e.getValue() == null) {
                continue;
            }
            for (String raw : e.getValue()) {
                if (raw == null) {
                    continue;
                }
                int semi = raw.indexOf(';');
                String pair = (semi > 0 ? raw.substring(0, semi) : raw).trim();
                if (pair.isEmpty()) {
                    continue;
                }
                if (pair.startsWith("ltv_session=")) {
                    return pair;
                }
                if (fallback.isEmpty()) {
                    fallback = pair;
                }
            }
        }
        return fallback;
    }

    // ------------------------------------------------------------------ collectors

    /**
     * One collector request. With the proxy switch on and a session in hand it goes through the
     * instance; when the instance cannot be reached at all it falls back to a direct request, so a
     * NAS that is down does not take the TV's working sources with it.
     */
    public static Resp fetch(String target, String referer, String accept) {
        if (viaProxy() && loggedIn()) {
            String path;
            try {
                path = "/api/proxy?url=" + URLEncoder.encode(target, "UTF-8");
            } catch (Exception e) {
                path = null;
            }
            if (path != null) {
                String effAccept = (accept == null || accept.isEmpty()) ? "*/*" : accept;
                Resp r = call(path, "GET", null, effAccept, true, referer);
                if (r.ok()) {
                    return r;
                }
            }
        }
        return direct(target, referer, accept);
    }

    /** A request straight to the collector, the way the app behaved before it had an instance. */
    public static Resp direct(String target, String referer, String accept) {
        Resp r = new Resp();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(target).openConnection();
            c.setConnectTimeout(DIRECT_MS);
            c.setReadTimeout(DIRECT_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", Api.UA);
            c.setRequestProperty("Accept", accept);
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (referer != null && !referer.isEmpty()) {
                c.setRequestProperty("Referer", referer);
            }
            r.code = c.getResponseCode();
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                r.raw = readBytes(in, c.getContentEncoding());
                r.body = new String(r.raw, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            r.error = describe(e);
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        return r;
    }

    // ------------------------------------------------------------------ source sync

    /**
     * Reads the collector list: first from the published {@code /tv-sources.json} (public, no
     * login needed), and only when none of those addresses answers from the instance's own
     * {@code /api/status} plus its subscriptions.
     */
    public static Sync syncSources() {
        return syncSources(true);
    }

    /**
     * Reads the collector list: when {@code force} is false and cached sources are within
     * {@code staleAfterMinutes}, reuses cached data directly; otherwise checks {@code /tv-sources.json}
     * with conditional {@code If-None-Match} ({@code 304 Not Modified}) and falls back to
     * {@code /api/status}.
     */
    public static Sync syncSources(boolean force) {
        Sync out = new Sync();
        // The list itself is public, but the proxy the collectors go through is not, so the
        // session is opened first rather than after the first 401.
        if (viaProxy()) {
            ensureLogin();
        }
        String cachedRemote = str(K_REMOTE, "");
        if (!force && !cachedRemote.isEmpty()) {
            int staleMin = parseIntSafe(str(K_SOURCES_STALE_MIN, "0"));
            long syncedAt = parseLongSafe(str(K_SOURCES_SYNCED_AT, "0"));
            if (staleMin > 0 && syncedAt > 0
                    && (System.currentTimeMillis() - syncedAt) < staleMin * 60_000L) {
                fillSyncFromCache(out, cachedRemote, "");
                return out;
            }
        }
        String savedEtag = !cachedRemote.isEmpty() ? str(K_SOURCES_ETAG, "") : "";
        String savedEtagUrl = str(K_SOURCES_ETAG_URL, "");
        String problem = "";
        for (String listUrl : sourcesUrls()) {
            String ifNoneMatch = (!savedEtag.isEmpty() && listUrl.equals(savedEtagUrl)) ? savedEtag : "";
            Resp r = publicGet(listUrl, ifNoneMatch);
            if (r.code == 304 && !cachedRemote.isEmpty()) {
                put(K_SOURCES_SYNCED_AT, String.valueOf(System.currentTimeMillis()));
                put(K_ACTIVE_SOURCES, listUrl);
                String newEtag = headerValue(r.headers, "ETag");
                if (!newEtag.isEmpty()) {
                    put(K_SOURCES_ETAG, newEtag);
                    put(K_SOURCES_ETAG_URL, listUrl);
                }
                fillSyncFromCache(out, cachedRemote, listUrl);
                return out;
            }
            if (!r.ok()) {
                problem = r.error != null ? r.error : "HTTP " + r.code;
                continue;
            }
            if (readPublishedList(r.body, listUrl, out)) {
                put(K_SOURCES_SYNCED_AT, String.valueOf(System.currentTimeMillis()));
                String etag = headerValue(r.headers, "ETag");
                if (!etag.isEmpty()) {
                    put(K_SOURCES_ETAG, etag);
                    put(K_SOURCES_ETAG_URL, listUrl);
                } else {
                    put(K_SOURCES_ETAG, "");
                    put(K_SOURCES_ETAG_URL, "");
                }
                return out;
            }
            problem = "源清单不是预期的 JSON";
        }
        Sync fallback = syncFromStatus();
        if (fallback.ok) {
            return fallback;
        }
        out.message = problem.isEmpty() ? fallback.message : problem + "；" + fallback.message;
        return out;
    }

    private static void fillSyncFromCache(Sync out, String cachedRemote, String listUrl) {
        out.sources.addAll(Sources.decode(cachedRemote));
        out.liveList.addAll(LiveSources.decode(str(K_LIVE_REMOTE, "")));
        out.liveSources = out.liveList.size();
        out.listUrl = listUrl;
        try {
            String metaRaw = str(K_SOURCES_META, "");
            if (!metaRaw.isEmpty()) {
                JSONObject meta = new JSONObject(metaRaw);
                out.version = meta.optString("version", "");
                out.passwordRequired = meta.optBoolean("passwordRequired", false);
                if (out.listUrl.isEmpty()) {
                    out.listUrl = meta.optString("listUrl", "");
                }
            }
        } catch (Exception ignored) {
        }
        out.notModified = true;
        out.ok = true;
    }

    /** The published list: {@code {name?, version?, instance?, staleAfterMinutes?, sources: [...], liveSources: [...]}}. */
    private static boolean readPublishedList(String body, String listUrl, Sync out) {
        try {
            JSONObject obj = new JSONObject(Sources.stripJsonArtifacts(body));
            JSONArray arr = obj.optJSONArray("sources");
            if (arr == null) {
                return false;
            }
            out.sources.addAll(Sources.parse(arr));
            JSONArray live = obj.optJSONArray("liveSources");
            out.liveList.addAll(LiveSources.parseList(live));
            out.liveSources = out.liveList.size();
            out.listUrl = listUrl;
            out.version = obj.optString("version");
            JSONObject instance = obj.optJSONObject("instance");
            if (instance != null) {
                if (!instance.optString("version").isEmpty()) {
                    out.version = instance.optString("version");
                }
                out.passwordRequired = instance.optBoolean("passwordRequired", false);
                adoptInstance(instance);
            }
            int staleMin = obj.optInt("staleAfterMinutes", obj.optInt("stale_after_minutes", 0));
            put(K_SOURCES_STALE_MIN, String.valueOf(Math.max(0, staleMin)));
            try {
                JSONObject meta = new JSONObject();
                meta.put("version", out.version);
                meta.put("passwordRequired", out.passwordRequired);
                meta.put("listUrl", listUrl);
                put(K_SOURCES_META, meta.toString());
            } catch (Exception ignored) {
            }
            out.ok = true;
            put(K_ACTIVE_SOURCES, listUrl);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Takes the instance addresses the list reports, unless the user has typed their own in the
     * settings dialog: the gateway may move, and the app should follow without being told.
     */
    private static void adoptInstance(JSONObject instance) {
        if ("1".equals(str(K_URLS_CUSTOM, ""))) {
            return;
        }
        String wan = trimUrl(instance.optString("wan"));
        String lan = trimUrl(instance.optString("lan"));
        if (!wan.isEmpty()) {
            put(K_URL, wan);
        }
        if (!lan.isEmpty()) {
            put(K_ALT, lan);
        }
    }

    /** A file on the instance that needs no session, with optional conditional ETag check. */
    private static Resp publicGet(String spec, String ifNoneMatch) {
        Resp r = new Resp();
        HttpURLConnection c = null;
        try {
            c = openInstance(spec);
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", Api.UA);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                c.setRequestProperty("If-None-Match", ifNoneMatch);
            }
            r.code = c.getResponseCode();
            r.headers = c.getHeaderFields();
            if (r.code != HttpURLConnection.HTTP_NOT_MODIFIED) {
                InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (in != null) {
                    r.raw = readBytes(in, c.getContentEncoding());
                    r.body = new String(r.raw, StandardCharsets.UTF_8);
                }
            }
        } catch (Exception e) {
            r.error = describe(e);
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        return r;
    }

    private static String headerValue(Map<String, List<String>> headers, String target) {
        if (headers == null || target == null) {
            return "";
        }
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() != null && target.equalsIgnoreCase(e.getKey()) && e.getValue() != null) {
                for (String v : e.getValue()) {
                    if (v != null && !v.trim().isEmpty()) {
                        return v.trim();
                    }
                }
            }
        }
        return "";
    }

    private static int parseIntSafe(String raw) {
        try {
            return raw == null || raw.trim().isEmpty() ? 0 : Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long parseLongSafe(String raw) {
        try {
            return raw == null || raw.trim().isEmpty() ? 0L : Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /**
     * The list as the instance itself reports it: the sources of {@code DEFAULT_SOURCES} plus
     * everything its subscriptions resolve to. This is the path for an instance that publishes no
     * {@code /tv-sources.json}.
     */
    private static Sync syncFromStatus() {
        Sync out = new Sync();
        Resp st = get("/api/status");
        if (st.error != null) {
            out.message = st.error;
            return out;
        }
        if (!st.ok()) {
            out.message = "实例返回 HTTP " + st.code;
            return out;
        }
        JSONObject status;
        try {
            status = new JSONObject(st.body);
        } catch (Exception e) {
            out.message = "实例返回的不是 JSON";
            return out;
        }
        out.version = status.optString("version");
        out.passwordRequired = status.optBoolean("passwordRequired");
        List<Sources.Source> merged = new ArrayList<>();
        List<Sources.Source> env = Sources.parse(status.optJSONArray("defaultSources"));
        out.fromEnv = env.size();
        addAll(merged, env);

        JSONArray subs = status.optJSONArray("defaultSubscriptions");
        for (int i = 0; subs != null && i < subs.length(); i++) {
            Object item = subs.opt(i);
            String url = item instanceof JSONObject ? ((JSONObject) item).optString("url") : (item == null ? "" : item.toString());
            url = url.trim();
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                continue;
            }
            List<Sources.Source> got = subscription(url);
            if (got == null) {
                out.subscriptionsFailed++;
            } else {
                out.fromSubscriptions += got.size();
                addAll(merged, got);
            }
        }
        out.sources.addAll(merged);
        List<LiveSources.LiveSource> live = LiveSources.parseList(status.optJSONArray("defaultLiveSources"));
        out.liveList.addAll(live);
        out.liveSources = out.liveList.size();
        out.ok = true;
        return out;
    }

    /** One subscription; null when it could not be read at all. */
    private static List<Sources.Source> subscription(String url) {
        // The instance parses both LibreTV lists and TVBOX configs and applies its own checks.
        if (loggedIn()) {
            String path;
            try {
                path = "/api/source-list?url=" + URLEncoder.encode(url, "UTF-8");
            } catch (Exception e) {
                path = null;
            }
            if (path != null) {
                Resp r = get(path);
                if (r.ok()) {
                    try {
                        return Sources.parse(new JSONObject(r.body).optJSONArray("sources"));
                    } catch (Exception ignored) {
                        // fall through to reading the subscription itself
                    }
                } else if (r.code == 401) {
                    authNeeded = true;
                    notifyAuth();
                }
            }
        }
        Resp r = direct(url, null, "application/json");
        if (!r.ok()) {
            return null;
        }
        try {
            return Sources.parseSubscription(r.body);
        } catch (Exception e) {
            return null;
        }
    }

    private static void addAll(List<Sources.Source> into, List<Sources.Source> more) {
        for (Sources.Source s : more) {
            boolean dup = false;
            for (Sources.Source have : into) {
                if (have.api.equalsIgnoreCase(s.api)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                into.add(s);
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    static byte[] readBytes(InputStream in, String encoding) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        try (InputStream stream = "gzip".equalsIgnoreCase(encoding) ? new GZIPInputStream(in) : in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = stream.read(buf)) != -1) {
                if (n == 0) {
                    continue;
                }
                total += n;
                if (total > MAX_BODY_BYTES) {
                    throw new IOException("响应体过大");
                }
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    static String describe(Exception e) {
        String name = e.getClass().getSimpleName();
        String msg = e.getMessage();
        if (e instanceof java.net.UnknownHostException) {
            return "域名解析失败";
        }
        if (e instanceof javax.net.ssl.SSLHandshakeException) {
            return "TLS 握手失败（证书不被信任或链路被拦）";
        }
        if (e instanceof java.net.SocketTimeoutException) {
            return "连接超时";
        }
        return msg == null || msg.isEmpty() ? name : name + ": " + msg;
    }
}
