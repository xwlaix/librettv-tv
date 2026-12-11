package com.gathin.librettv;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ServerTest {

    private MemStore store;
    private final List<MockHttpServer> servers = new ArrayList<>();
    private final List<ExecutorService> executors = new ArrayList<>();

    @Before
    public void setUp() {
        store = new MemStore();
        Server.resetForTest(store);
        Server.setDefaults("", "", "", "");
    }

    @After
    public void tearDown() {
        for (MockHttpServer s : servers) {
            s.stop();
        }
        servers.clear();
        for (ExecutorService es : executors) {
            es.shutdownNow();
        }
        executors.clear();
        Server.resetForTest(null);
        Server.setDefaults("", "", "", "");
    }

    @Test
    public void basesPrioritizesLanAndDeduplicatesActiveBase() throws Exception {
        AtomicInteger wanHits = new AtomicInteger();
        AtomicInteger lanHits = new AtomicInteger();

        // Returning null closes the socket immediately to simulate an unreachable host without waiting for timeouts.
        MockHttpServer wanServer = startServer(false, req -> {
            wanHits.incrementAndGet();
            return null;
        });
        MockHttpServer lanServer = startServer(false, req -> {
            lanHits.incrementAndGet();
            return MockResponse.text(200, "lan-ok");
        });

        String wanUrl = wanServer.baseUrl();
        String lanUrl = lanServer.baseUrl();

        // 1. K_ACTIVE_BASE matches K_URL and fails: K_URL is tried once (deduped), then falls back to LAN.
        // Use POST (fixed-length streaming) so HttpURLConnection does not perform its own internal GET retry on EOF.
        store.put(Server.K_URL, wanUrl);
        store.put(Server.K_ALT, lanUrl);
        store.put(Server.K_ACTIVE_BASE, wanUrl);

        Server.Resp resp = Server.post("/api/ping", "{}");
        assertTrue(resp.ok());
        assertEquals("lan-ok", resp.body);
        assertEquals(1, wanHits.get());
        assertEquals(1, lanHits.get());
        assertEquals(lanUrl, store.get(Server.K_ACTIVE_BASE, ""));

        // 2. Without K_ACTIVE_BASE, LAN is tried before WAN even when WAN is dead.
        wanHits.set(0);
        lanHits.set(0);
        store.put(Server.K_ACTIVE_BASE, "");
        store.put(Server.K_URL, deadLocalUrl());
        store.put(Server.K_ALT, lanUrl);

        Server.Resp lanFirst = Server.get("/api/ping");
        assertTrue(lanFirst.ok());
        assertEquals("lan-ok", lanFirst.body);
        assertEquals(1, lanHits.get());

        // 3. Even if WAN is reachable, LAN is preferred first so WAN receives zero requests.
        lanHits.set(0);
        wanHits.set(0);
        store.put(Server.K_ACTIVE_BASE, "");
        store.put(Server.K_URL, wanUrl);
        store.put(Server.K_ALT, lanUrl);

        Server.Resp preferLan = Server.get("/api/ping");
        assertTrue(preferLan.ok());
        assertEquals(1, lanHits.get());
        assertEquals(0, wanHits.get());
    }

    @Test
    public void concurrent401TriggersOnlyOnePostApiAuth() throws Exception {
        AtomicInteger authCalls = new AtomicInteger();
        AtomicInteger proxySuccess = new AtomicInteger();

        MockHttpServer server = startServer(true, req -> {
            if ("/api/auth".equals(req.path)) {
                authCalls.incrementAndGet();
                try {
                    Thread.sleep(40);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                JSONObject json = new JSONObject(req.body);
                if (!"secret123".equals(json.optString("password"))) {
                    return MockResponse.text(401, "bad-password");
                }
                return MockResponse.text(200, "{\"ok\":true}")
                        .header("Set-Cookie", "ltv_session=valid_tok; Path=/; HttpOnly");
            }
            if ("/api/proxy".equals(req.path)) {
                String cookie = req.headers.get("cookie");
                if ("ltv_session=valid_tok".equals(cookie)) {
                    proxySuccess.incrementAndGet();
                    return MockResponse.text(200, "proxied-data");
                }
                return MockResponse.text(401, "unauthorized");
            }
            return MockResponse.text(404, "not-found");
        });

        store.put(Server.K_URL, server.baseUrl());
        Server.setPassword("secret123");
        store.put(Server.K_COOKIE, "ltv_session=stale_tok");

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        executors.add(pool);
        CyclicBarrier barrier = new CyclicBarrier(threads);
        List<Callable<Server.Resp>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return Server.get("/api/proxy?url=https%3A%2F%2Fexample.com%2Fvod");
            });
        }

        List<Future<Server.Resp>> futures = pool.invokeAll(tasks, 15, TimeUnit.SECONDS);
        for (Future<Server.Resp> f : futures) {
            Server.Resp r = f.get();
            assertEquals(200, r.code);
            assertEquals("proxied-data", r.body);
        }
        assertEquals(1, authCalls.get());
        assertEquals(threads, proxySuccess.get());
    }

    @Test
    public void syncSourcesReadsTvSourcesJsonAndRespectsCustomUrlsFlag() throws Exception {
        String publishedJson = "{\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"instance\": {\n"
                + "    \"version\": \"2.3.4\",\n"
                + "    \"passwordRequired\": true,\n"
                + "    \"wan\": \"https://wan.example.com:8443/\",\n"
                + "    \"lan\": \"http://192.168.10.20:3000/\"\n"
                + "  },\n"
                + "  \"sources\": [\n"
                + "    {\"name\": \"主源\", \"url\": \"https://src.example.com/api.php/provide/vod\", \"isAdult\": false}\n"
                + "  ],\n"
                + "  \"liveSources\": [{\"name\": \"CCTV1\", \"url\": \"http://127.0.0.1/live.m3u\"}]\n"
                + "}";

        MockHttpServer server = startServer(false, req -> {
            if ("/tv-sources.json".equals(req.path)) {
                return MockResponse.text(200, publishedJson);
            }
            return MockResponse.text(404, "not-found");
        });

        String listUrl = server.baseUrl() + "/tv-sources.json";
        Server.setDefaults("", "", "", listUrl);

        Server.Sync sync = Server.syncSources();
        assertTrue(sync.ok);
        assertEquals(listUrl, sync.listUrl);
        assertEquals("2.3.4", sync.version);
        assertTrue(sync.passwordRequired);
        assertEquals(1, sync.sources.size());
        assertEquals("主源", sync.sources.get(0).name);
        assertEquals(1, sync.liveSources);
        assertEquals(1, sync.liveList.size());
        assertEquals("CCTV1", sync.liveList.get(0).name);
        assertEquals("http://127.0.0.1/live.m3u", sync.liveList.get(0).url);
        assertEquals("https://wan.example.com:8443", Server.url());
        assertEquals("http://192.168.10.20:3000", Server.altUrl());

        // Setting custom URLs sets K_URLS_CUSTOM=1; subsequent syncs must not overwrite K_URL / K_ALT.
        Server.setUrls("https://custom-wan.example.com/", "http://10.0.0.99:8080/");
        assertEquals("1", store.get(Server.K_URLS_CUSTOM, ""));

        Server.Sync secondSync = Server.syncSources();
        assertTrue(secondSync.ok);
        assertEquals("https://custom-wan.example.com", Server.url());
        assertEquals("http://10.0.0.99:8080", Server.altUrl());
    }

    @Test
    public void syncSourcesFallsBackToApiStatusWhenAllPublishedListsFail() throws Exception {
        String statusJson = "{\n"
                + "  \"version\": \"1.8.2\",\n"
                + "  \"passwordRequired\": false,\n"
                + "  \"defaultSources\": [\n"
                + "    {\"name\": \"状态源A\", \"url\": \"https://a.example.com/api.php/provide/vod\"},\n"
                + "    {\"name\": \"状态源B\", \"url\": \"https://b.example.com/api.php/provide/vod\", \"isAdult\": true}\n"
                + "  ],\n"
                + "  \"defaultSubscriptions\": []\n"
                + "}";

        MockHttpServer server = startServer(false, req -> {
            if ("/bad-404.json".equals(req.path)) {
                return MockResponse.text(404, "missing");
            }
            if ("/bad-json.json".equals(req.path)) {
                return MockResponse.text(200, "{not-valid-json");
            }
            if ("/api/status".equals(req.path)) {
                return MockResponse.text(200, statusJson);
            }
            return MockResponse.text(404, "not-found");
        });

        String base = server.baseUrl();
        store.put(Server.K_URL, base);
        Server.setSourcesUrls(base + "/bad-404.json, " + base + "/bad-json.json");

        Server.Sync sync = Server.syncSources();
        assertTrue(sync.ok);
        assertEquals("", sync.listUrl);
        assertEquals("1.8.2", sync.version);
        assertFalse(sync.passwordRequired);
        assertEquals(2, sync.fromEnv);
        assertEquals(2, sync.sources.size());
        assertEquals("状态源A", sync.sources.get(0).name);
        assertEquals("状态源B", sync.sources.get(1).name);
        assertTrue(sync.sources.get(1).adult);
    }

    @Test
    public void fetchFallsBackToDirectWhenProxyIsUnreachable() throws Exception {
        AtomicReference<String> seenReferer = new AtomicReference<>();
        MockHttpServer targetServer = startServer(false, req -> {
            seenReferer.set(req.headers.get("referer"));
            return MockResponse.text(200, "{\"list\":[{\"vod_name\":\"直连成功\"}]}");
        });

        Server.setViaProxy(true);
        store.put(Server.K_COOKIE, "ltv_session=active");
        store.put(Server.K_URL, deadLocalUrl());
        store.put(Server.K_ALT, "");

        String targetUrl = targetServer.baseUrl() + "/api.php/provide/vod?ac=list";
        Server.Resp resp = Server.fetch(targetUrl, "https://ref.example.com/", "application/json");

        assertTrue(resp.ok());
        assertEquals(200, resp.code);
        assertTrue(resp.body.contains("直连成功"));
        assertEquals("https://ref.example.com/", seenReferer.get());
    }

    @Test
    public void fetchFallsBackToDirectOnProxyNon2xxAndForwardsReferer() throws Exception {
        AtomicReference<String> proxyReferer = new AtomicReference<>();
        AtomicReference<String> directReferer = new AtomicReference<>();

        MockHttpServer proxyServer = startServer(false, req -> {
            if ("/api/proxy".equals(req.path)) {
                proxyReferer.set(req.headers.get("referer"));
                return MockResponse.text(400, "{\"error\":\"无效的 URL\"}");
            }
            return MockResponse.text(404, "not-found");
        });
        MockHttpServer lanCollector = startServer(false, req -> {
            directReferer.set(req.headers.get("referer"));
            return MockResponse.text(200, "{\"list\":[{\"vod_name\":\"内网直连成功\"}]}");
        });

        Server.setViaProxy(true);
        store.put(Server.K_COOKIE, "ltv_session=active");
        store.put(Server.K_URL, proxyServer.baseUrl());
        store.put(Server.K_ALT, "");

        String targetUrl = lanCollector.baseUrl() + "/api.php/provide/vod?ac=list";
        Server.Resp resp = Server.fetch(targetUrl, "https://collector.example.com/", "application/json");

        assertTrue(resp.ok());
        assertEquals(200, resp.code);
        assertTrue(resp.body.contains("内网直连成功"));
        assertEquals("https://collector.example.com/", proxyReferer.get());
        assertEquals("https://collector.example.com/", directReferer.get());
    }

    @Test
    public void proxyUrlsOrdersCandidatesAndMarkActiveBasePersistsSelection() {
        store.put(Server.K_URL, "https://wan.example.com");
        store.put(Server.K_ALT, "http://192.168.1.9:3000");
        store.put(Server.K_ACTIVE_BASE, "http://192.168.1.9:3000");

        List<String> urls = Server.proxyUrls("https://cdn.example.com/v.m3u8");
        assertEquals(2, urls.size());
        assertTrue(urls.get(0).startsWith("http://192.168.1.9:3000/api/proxy?url="));
        assertTrue(urls.get(1).startsWith("https://wan.example.com/api/proxy?url="));

        Server.markActiveBase("https://wan.example.com/");
        assertEquals("https://wan.example.com", store.get(Server.K_ACTIVE_BASE, ""));

        // Unconfigured base must be ignored
        Server.markActiveBase("https://evil.example.com");
        assertEquals("https://wan.example.com", store.get(Server.K_ACTIVE_BASE, ""));
    }

    @Test
    public void syncSourcesSupportsEtag304AndStaleAfterMinutesCache() throws Exception {
        String publishedJson = "{\n"
                + "  \"version\": \"2.0\",\n"
                + "  \"staleAfterMinutes\": 30,\n"
                + "  \"sources\": [\n"
                + "    {\"key\": \"main_src\", \"name\": \"主站\", \"url\": \"https://main.example.com/api.php/provide/vod\"}\n"
                + "  ]\n"
                + "}";
        AtomicInteger listHits = new AtomicInteger();
        AtomicReference<String> lastIfNoneMatch = new AtomicReference<>();

        MockHttpServer server = startServer(false, req -> {
            if ("/tv-sources.json".equals(req.path)) {
                int hit = listHits.incrementAndGet();
                lastIfNoneMatch.set(req.headers.get("if-none-match"));
                if ("\"etag-v1\"".equals(req.headers.get("if-none-match"))) {
                    return MockResponse.text(304, "");
                }
                return MockResponse.text(200, publishedJson).header("ETag", "\"etag-v1\"");
            }
            return MockResponse.text(404, "not-found");
        });

        String listUrl = server.baseUrl() + "/tv-sources.json";
        Server.setSourcesUrls(listUrl);

        // 1. Initial sync fetches 200 and stores ETag + staleAfterMinutes.
        Server.Sync first = Server.syncSources(true);
        assertTrue(first.ok);
        assertFalse(first.notModified);
        assertEquals(1, listHits.get());
        assertEquals(1, first.sources.size());
        assertEquals("main_src", first.sources.get(0).key);
        PrefsHelperSimulateSave(store, first.sources, first.liveList);

        // 2. Non-forced sync inside staleAfterMinutes skips network cleanly.
        Server.Sync staleSkip = Server.syncSources(false);
        assertTrue(staleSkip.ok);
        assertTrue(staleSkip.notModified);
        assertEquals(1, listHits.get());
        assertEquals(1, staleSkip.sources.size());

        // 3. Forced sync sends If-None-Match and handles 304 Not Modified without failing.
        Server.Sync conditional = Server.syncSources(true);
        assertTrue(conditional.ok);
        assertTrue(conditional.notModified);
        assertEquals("\"etag-v1\"", lastIfNoneMatch.get());
        assertEquals(2, listHits.get());
        assertEquals("main_src", conditional.sources.get(0).key);
    }

    private static void PrefsHelperSimulateSave(Server.Store s, List<Sources.Source> sources, List<LiveSources.LiveSource> live) {
        s.put(Server.K_REMOTE, Sources.encode(sources));
        s.put(Server.K_LIVE_REMOTE, LiveSources.encode(live));
    }

    @Test
    public void readBytesThrowsWhenExceeding16MbAndAcceptsExactLimit() throws IOException {
        int limit = 16 * 1024 * 1024;

        byte[] exact = Server.readBytes(new FixedByteStream(limit), null);
        assertEquals(limit, exact.length);

        try {
            Server.readBytes(new FixedByteStream(limit + 1), null);
            fail("Expected IOException when response exceeds 16MB");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    private MockHttpServer startServer(boolean multithreaded, MockHandler handler) throws IOException {
        MockHttpServer server = new MockHttpServer(multithreaded, handler);
        server.start();
        servers.add(server);
        return server;
    }

    private static String deadLocalUrl() throws IOException {
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return "http://127.0.0.1:" + ss.getLocalPort();
        }
    }

    private interface MockHandler {
        MockResponse handle(MockRequest req) throws Exception;
    }

    private static final class MockRequest {
        final String path;
        final Map<String, String> headers;
        final String body;

        MockRequest(String path, Map<String, String> headers, String body) {
            this.path = path;
            this.headers = headers;
            this.body = body;
        }
    }

    private static final class MockResponse {
        final int code;
        final byte[] body;
        final List<String[]> headers = new ArrayList<>();

        MockResponse(int code, byte[] body) {
            this.code = code;
            this.body = body;
        }

        static MockResponse text(int code, String body) {
            return new MockResponse(code, body.getBytes(StandardCharsets.UTF_8));
        }

        MockResponse header(String name, String value) {
            headers.add(new String[]{name, value});
            return this;
        }
    }

    /** Minimal pure-JDK ServerSocket HTTP/1.1 server so unit tests avoid jdk.httpserver module issues. */
    private static final class MockHttpServer {
        private final ServerSocket serverSocket;
        private final ExecutorService workers;
        private final MockHandler handler;
        private volatile boolean running;

        MockHttpServer(boolean multithreaded, MockHandler handler) throws IOException {
            this.serverSocket = new ServerSocket();
            this.serverSocket.bind(new InetSocketAddress("127.0.0.1", 0));
            this.workers = multithreaded ? Executors.newCachedThreadPool() : Executors.newSingleThreadExecutor();
            this.handler = handler;
        }

        void start() {
            running = true;
            Thread acceptThread = new Thread(() -> {
                while (running) {
                    try {
                        final Socket socket = serverSocket.accept();
                        workers.submit(() -> serve(socket));
                    } catch (IOException e) {
                        if (running) {
                            break;
                        }
                    }
                }
            }, "mock-http-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        void stop() {
            running = false;
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            workers.shutdownNow();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + serverSocket.getLocalPort();
        }

        private void serve(Socket socket) {
            try (Socket s = socket) {
                s.setSoTimeout(5000);
                InputStream in = s.getInputStream();
                String requestLine = readLine(in);
                if (requestLine == null || requestLine.isEmpty()) {
                    return;
                }
                String[] parts = requestLine.split(" ");
                String target = parts.length > 1 ? parts[1] : "/";
                int qIdx = target.indexOf('?');
                String path = qIdx >= 0 ? target.substring(0, qIdx) : target;

                Map<String, String> headers = new HashMap<>();
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                                line.substring(colon + 1).trim());
                    }
                }

                int contentLength = 0;
                String cl = headers.get("content-length");
                if (cl != null) {
                    try {
                        contentLength = Integer.parseInt(cl);
                    } catch (NumberFormatException ignored) {
                    }
                }
                String body = contentLength > 0 ? readFixed(in, contentLength) : "";

                MockResponse resp = handler.handle(new MockRequest(path, headers, body));
                if (resp == null) {
                    return;
                }

                OutputStream out = s.getOutputStream();
                StringBuilder head = new StringBuilder();
                head.append("HTTP/1.1 ").append(resp.code).append(" OK\r\n");
                head.append("Content-Type: application/json; charset=utf-8\r\n");
                head.append("Content-Length: ").append(resp.body.length).append("\r\n");
                head.append("Connection: close\r\n");
                for (String[] h : resp.headers) {
                    head.append(h[0]).append(": ").append(h[1]).append("\r\n");
                }
                head.append("\r\n");
                out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
                out.write(resp.body);
                out.flush();
            } catch (Exception ignored) {
            }
        }

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int prev = -1;
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') {
                    byte[] raw = bos.toByteArray();
                    int len = (prev == '\r' && raw.length > 0) ? raw.length - 1 : raw.length;
                    return new String(raw, 0, len, StandardCharsets.ISO_8859_1);
                }
                bos.write(b);
                prev = b;
            }
            if (bos.size() == 0) {
                return null;
            }
            return new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
        }

        private static String readFixed(InputStream in, int length) throws IOException {
            byte[] buf = new byte[length];
            int offset = 0;
            while (offset < length) {
                int n = in.read(buf, offset, length - offset);
                if (n == -1) {
                    break;
                }
                offset += n;
            }
            return new String(buf, 0, offset, StandardCharsets.UTF_8);
        }
    }

    private static final class FixedByteStream extends InputStream {
        private int remaining;

        FixedByteStream(int size) {
            this.remaining = size;
        }

        @Override
        public int read() {
            if (remaining <= 0) {
                return -1;
            }
            remaining--;
            return 'a';
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (remaining <= 0) {
                return -1;
            }
            int toRead = Math.min(len, remaining);
            remaining -= toRead;
            return toRead;
        }
    }

    private static final class MemStore implements Server.Store {
        private final Map<String, String> map = new ConcurrentHashMap<>();

        @Override
        public String get(String key, String def) {
            String v = map.get(key);
            return v == null ? def : v;
        }

        @Override
        public void put(String key, String value) {
            if (value == null) {
                map.remove(key);
            } else {
                map.put(key, value);
            }
        }
    }
}
