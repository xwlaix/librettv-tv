package com.gathin.librettv;

import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class LanHelperServerTest {

    private final List<LanHelperServer> startedServers = new ArrayList<>();

    @After
    public void tearDown() {
        for (LanHelperServer s : startedServers) {
            s.stop();
        }
        startedServers.clear();
    }

    @Test
    public void servesHtmlTriggersSearchAndConfigCallbacksAndFallsBackPort() throws Exception {
        CountDownLatch searchLatch = new CountDownLatch(1);
        AtomicReference<String> searchedKeyword = new AtomicReference<>();

        CountDownLatch configLatch = new CountDownLatch(1);
        AtomicReference<String[]> receivedConfig = new AtomicReference<>();

        LanHelperServer.Defaults defaults = new LanHelperServer.Defaults();
        defaults.sourcesUrls = "https://example.com/tv-sources.json";
        defaults.url = "https://wan.example.com";
        defaults.alt = "http://192.168.1.2:3000";
        defaults.liveUrls = "http://192.168.1.2/live.m3u";

        LanHelperServer server = new LanHelperServer(new LanHelperServer.Callback() {
            @Override
            public void onRemoteSearch(String keyword) {
                searchedKeyword.set(keyword);
                searchLatch.countDown();
            }

            @Override
            public void onRemoteConfig(String sourcesUrls, String url, String alt, String password, String liveUrls) {
                receivedConfig.set(new String[]{sourcesUrls, url, alt, password, liveUrls});
                configLatch.countDown();
            }
        }, defaults);

        String lanUrl = server.start();
        startedServers.add(server);
        assertTrue(lanUrl.startsWith("http://"));
        assertTrue(server.port() > 0);

        String baseUrl = "http://127.0.0.1:" + server.port();
        String token = server.token();
        assertTrue(token != null && !token.isEmpty());
        assertTrue(lanUrl.endsWith("/?t=" + token));

        // 0. 未携带 token 访问会被 403 拒绝，且不会触发回调
        HttpResp deniedGet = request("GET", baseUrl + "/", null, null);
        assertEquals(403, deniedGet.code);
        HttpResp deniedSearch = request("POST", baseUrl + "/api/search", "{\"q\":\"非法请求\"}", null);
        assertEquals(403, deniedSearch.code);
        HttpResp deniedConfig = request("POST", baseUrl + "/api/config", "{\"url\":\"https://evil.com\"}", "wrong-token");
        assertEquals(403, deniedConfig.code);

        // 1. GET /?t=<token> 返回 200 且包含 HTML 标题、卡片与内嵌 token
        HttpResp getResp = request("GET", baseUrl + "/?t=" + token, null, null);
        assertEquals(200, getResp.code);
        assertTrue(getResp.body.contains("<title>LibreTV 电视助手</title>"));
        assertTrue(getResp.body.contains("class=\"card\""));
        assertTrue(getResp.body.contains("推送搜片到电视"));
        assertTrue(getResp.body.contains("推送实例与直播源配置"));
        assertTrue(getResp.body.contains(token));

        // 2. POST /api/search 携带 X-Helper-Token 传入 {"q":"庆余年"} 触发 onRemoteSearch("庆余年")
        HttpResp searchResp = request("POST", baseUrl + "/api/search", "{\"q\":\"庆余年\"}", token);
        assertEquals(200, searchResp.code);
        assertEquals("{\"ok\":true}", searchResp.body.trim());
        assertTrue(searchLatch.await(3, TimeUnit.SECONDS));
        assertEquals("庆余年", searchedKeyword.get());

        // 3. POST /api/config 携带 X-Helper-Token 传入 JSON 触发 onRemoteConfig(...)
        String configJson = "{"
                + "\"sourcesUrls\":\"https://src.example.com/tv-sources.json\","
                + "\"url\":\"https://nas.example.com:8443\","
                + "\"alt\":\"http://192.168.10.8:3000\","
                + "\"password\":\"pass123\","
                + "\"liveUrls\":\"http://192.168.10.8/iptv.m3u\""
                + "}";
        HttpResp configResp = request("POST", baseUrl + "/api/config", configJson, token);
        assertEquals(200, configResp.code);
        assertEquals("{\"ok\":true}", configResp.body.trim());
        assertTrue(configLatch.await(3, TimeUnit.SECONDS));
        String[] cfg = receivedConfig.get();
        assertEquals("https://src.example.com/tv-sources.json", cfg[0]);
        assertEquals("https://nas.example.com:8443", cfg[1]);
        assertEquals("http://192.168.10.8:3000", cfg[2]);
        assertEquals("pass123", cfg[3]);
        assertEquals("http://192.168.10.8/iptv.m3u", cfg[4]);

        // 4. 端口占用时启动第二个实例应自动回退到其他可用端口
        LanHelperServer second = new LanHelperServer(null);
        second.start();
        startedServers.add(second);
        assertTrue(second.port() > 0);
        assertNotEquals(server.port(), second.port());
    }

    private static HttpResp request(String method, String url, String jsonBody, String token) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setRequestMethod(method);
            if (token != null) {
                conn.setRequestProperty("X-Helper-Token", token);
            }
            if (jsonBody != null) {
                byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(payload.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = in == null ? "" : readAll(in);
            return new HttpResp(code, body);
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream stream = in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static final class HttpResp {
        final int code;
        final String body;

        HttpResp(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }
}
