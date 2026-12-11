package com.gathin.librettv;

import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LiveSourcesTest {

    @After
    public void tearDown() {
        LiveSources.apply(Collections.emptyList(), Collections.emptyList());
        Server.resetForTest(null);
    }

    @Test
    public void parsePlaylistParsesStandardM3uFiltersNonHttpAndDeduplicatesByUrl() {
        String m3u = "\uFEFF#EXTM3U\n"
                + "#EXTINF:-1 tvg-id=\"cctv1\" tvg-name=\"CCTV-1\" tvg-logo=\"https://img.example.com/cctv1.png\" group-title=\"央视\",CCTV1 综合\n"
                + "#EXTVLCOPT:http-user-agent=VLC/3.0\n"
                + "https://live.example.com/cctv1.m3u8\n"
                + "\n"
                + "#EXTINF:-1 tvg-name=\"CCTV-2\" tvg-logo=\"https://img.example.com/cctv2.png\",\n"
                + "#EXTGRP:央视频道\n"
                + "http://live.example.com/cctv2.m3u8\n"
                + "\n"
                + "#EXTINF:-1,无分组频道\n"
                + "https://live.example.com/nogroup.m3u8\n"
                + "\n"
                + "#EXTINF:-1 group-title=\"非法协议\",RTSP频道\n"
                + "rtsp://live.example.com/stream\n"
                + "\n"
                + "#EXTINF:-1 group-title=\"重复组\",CCTV1 重复\n"
                + "https://live.example.com/cctv1.m3u8\n";

        List<LiveSources.Channel> channels = LiveSources.parsePlaylist(m3u, " 主力直播源 ");
        assertEquals(3, channels.size());

        LiveSources.Channel ch1 = channels.get(0);
        assertEquals("CCTV1 综合", ch1.name);
        assertEquals("https://live.example.com/cctv1.m3u8", ch1.url);
        assertEquals("央视", ch1.group);
        assertEquals("https://img.example.com/cctv1.png", ch1.logo);
        assertEquals("主力直播源", ch1.sourceName);

        LiveSources.Channel ch2 = channels.get(1);
        assertEquals("CCTV-2", ch2.name);
        assertEquals("http://live.example.com/cctv2.m3u8", ch2.url);
        assertEquals("央视频道", ch2.group);
        assertEquals("https://img.example.com/cctv2.png", ch2.logo);

        LiveSources.Channel ch3 = channels.get(2);
        assertEquals("无分组频道", ch3.name);
        assertEquals("https://live.example.com/nogroup.m3u8", ch3.url);
        assertEquals("未分组", ch3.group);
        assertEquals("", ch3.logo);
    }

    @Test
    public void parsePlaylistParsesTxtFormatWithGenreGroups() {
        String txt = "湖南卫视,http://live.example.com/hunan.m3u8\n"
                + "央视,#genre#\n"
                + "CCTV1,http://live.example.com/cctv1.m3u8\n"
                + "CCTV5+，https://live.example.com/cctv5p.m3u8\n"
                + "卫视，#genre#\n"
                + "浙江卫视,http://live.example.com/zj.m3u8\n"
                + "无效协议,rtmp://live.example.com/bad\n";

        List<LiveSources.Channel> channels = LiveSources.parsePlaylist(txt, "TXT源");
        assertEquals(4, channels.size());

        assertEquals("湖南卫视", channels.get(0).name);
        assertEquals("未分组", channels.get(0).group);

        assertEquals("CCTV1", channels.get(1).name);
        assertEquals("http://live.example.com/cctv1.m3u8", channels.get(1).url);
        assertEquals("央视", channels.get(1).group);

        assertEquals("CCTV5+", channels.get(2).name);
        assertEquals("https://live.example.com/cctv5p.m3u8", channels.get(2).url);
        assertEquals("央视", channels.get(2).group);

        assertEquals("浙江卫视", channels.get(3).name);
        assertEquals("http://live.example.com/zj.m3u8", channels.get(3).url);
        assertEquals("卫视", channels.get(3).group);
        assertEquals("TXT源", channels.get(3).sourceName);
    }

    @Test
    public void parseCustomUrlsSupportsCommaNewlineNamedPairsAndBareUrls() {
        String raw = "家庭直播,http://192.168.1.10:8080/tv.m3u,https://cdn.example.com/live.m3u\n"
                + "备用线路，https://backup.example.com/list.txt\n"
                + "HTTPS://CDN.EXAMPLE.COM/live.m3u\n"
                + "rtsp://ignored.example.com/stream";

        List<LiveSources.LiveSource> parsed = LiveSources.parseCustomUrls(raw);
        assertEquals(3, parsed.size());

        assertEquals("家庭直播", parsed.get(0).name);
        assertEquals("http://192.168.1.10:8080/tv.m3u", parsed.get(0).url);
        assertFalse(parsed.get(0).remote);

        assertEquals("cdn.example.com", parsed.get(1).name);
        assertEquals("https://cdn.example.com/live.m3u", parsed.get(1).url);
        assertFalse(parsed.get(1).remote);

        assertEquals("备用线路", parsed.get(2).name);
        assertEquals("https://backup.example.com/list.txt", parsed.get(2).url);
        assertFalse(parsed.get(2).remote);

        assertTrue(LiveSources.parseCustomUrls("").isEmpty());
        assertTrue(LiveSources.parseCustomUrls(null).isEmpty());
    }

    @Test
    public void applyMergesRemoteFirstAndDeduplicatesCaseInsensitivelyByUrl() {
        LiveSources.LiveSource r1 = new LiveSources.LiveSource(
                "k1", "远程主源", "https://Example.COM/live.m3u", "", true);
        LiveSources.LiveSource r2 = new LiveSources.LiveSource(
                "k2", "远程重复", "https://example.com/live.m3u", "", true);
        LiveSources.LiveSource c1 = new LiveSources.LiveSource(
                "k3", "自定义冲突源", "  HTTPS://example.com/live.m3u  ", "", false);
        LiveSources.LiveSource c2 = new LiveSources.LiveSource(
                "k4", "自定义独立源", "http://127.0.0.1/custom.m3u", "", false);

        LiveSources.apply(Arrays.asList(r1, r2), Arrays.asList(c1, c2));

        List<LiveSources.LiveSource> all = LiveSources.ALL;
        assertEquals(2, all.size());
        assertEquals("远程主源", all.get(0).name);
        assertEquals("https://Example.COM/live.m3u", all.get(0).url);
        assertTrue(all.get(0).remote);

        assertEquals("自定义独立源", all.get(1).name);
        assertEquals("http://127.0.0.1/custom.m3u", all.get(1).url);
        assertFalse(all.get(1).remote);
    }

    @Test
    public void decodePlaylistBytesHandlesUtf8BomAndGbkFallback() {
        String txt = "央视,#genre#\nCCTV1 综合,http://live.example.com/cctv1.m3u8\n";
        byte[] utf8 = txt.getBytes(StandardCharsets.UTF_8);
        byte[] bomUtf8 = new byte[utf8.length + 3];
        bomUtf8[0] = (byte) 0xEF;
        bomUtf8[1] = (byte) 0xBB;
        bomUtf8[2] = (byte) 0xBF;
        System.arraycopy(utf8, 0, bomUtf8, 3, utf8.length);
        assertEquals(txt, LiveSources.decodePlaylistBytes(bomUtf8));

        byte[] gbkBytes = txt.getBytes(Charset.forName("GBK"));
        String decodedGbk = LiveSources.decodePlaylistBytes(gbkBytes);
        assertEquals(txt, decodedGbk);
        List<LiveSources.Channel> channels = LiveSources.parsePlaylist(decodedGbk, "GBK源");
        assertEquals(1, channels.size());
        assertEquals("央视", channels.get(0).group);
        assertEquals("CCTV1 综合", channels.get(0).name);
    }

    @Test
    public void parseInstancePlaylistMatchesApiExamplesAndFetchFallsBackOn400() throws Exception {
        String apiJson = "{\n"
                + "  \"channels\": [\n"
                + "    {\n"
                + "      \"id\": \"CCTV13\",\n"
                + "      \"name\": \"CCTV13\",\n"
                + "      \"url\": \"http://ali-m-l.cztv.com/live/1080p.m3u8\",\n"
                + "      \"logo\": \"https://tb.zbds.top/logo/CCTV13.png\",\n"
                + "      \"group\": \"央视频道\",\n"
                + "      \"tvgId\": \"CCTV13\",\n"
                + "      \"rawName\": \"CCTV13\"\n"
                + "    },\n"
                + "    {\"id\": \"bad\", \"name\": \"无效\", \"url\": \"rtsp://bad/1\"}\n"
                + "  ],\n"
                + "  \"groups\": [\"央视频道\"]\n"
                + "}";
        List<LiveSources.Channel> parsed = LiveSources.parseInstancePlaylist(apiJson, "央行清单");
        assertEquals(1, parsed.size());
        assertEquals("CCTV13", parsed.get(0).name);
        assertEquals("央视频道", parsed.get(0).group);
        assertEquals("https://tb.zbds.top/logo/CCTV13.png", parsed.get(0).logo);
        assertEquals("央行清单", parsed.get(0).sourceName);

        final AtomicInteger instanceCalls = new AtomicInteger();
        final String gbkPlaylist = "地方,#genre#\n重庆卫视,http://192.168.1.5/cq.m3u8\n";
        final byte[] gbkBytes = gbkPlaylist.getBytes(Charset.forName("GBK"));

        ServerSocket ss = new ServerSocket();
        ss.bind(new InetSocketAddress("127.0.0.1", 0));
        Thread serverThread = new Thread(() -> {
            while (!ss.isClosed()) {
                try (Socket s = ss.accept()) {
                    InputStream in = s.getInputStream();
                    StringBuilder req = new StringBuilder();
                    int c;
                    while ((c = in.read()) != -1) {
                        req.append((char) c);
                        if (req.toString().endsWith("\r\n\r\n")) {
                            break;
                        }
                    }
                    String firstLine = req.toString().split("\\r?\\n")[0];
                    byte[] body;
                    int code;
                    if (firstLine.contains("/api/live/playlist") || firstLine.contains("/api/proxy")) {
                        instanceCalls.incrementAndGet();
                        code = 400;
                        body = "{\"error\":\"无效的 URL\"}".getBytes(StandardCharsets.UTF_8);
                    } else {
                        code = 200;
                        body = gbkBytes;
                    }
                    OutputStream out = s.getOutputStream();
                    String head = "HTTP/1.1 " + code + " OK\r\nContent-Length: " + body.length
                            + "\r\nConnection: close\r\n\r\n";
                    out.write(head.getBytes(StandardCharsets.US_ASCII));
                    out.write(body);
                    out.flush();
                } catch (IOException ignored) {
                    break;
                }
            }
        }, "live-test-http");
        serverThread.setDaemon(true);
        serverThread.start();

        try {
            final Map<String, String> mem = new ConcurrentHashMap<>();
            Server.resetForTest(new Server.Store() {
                @Override
                public String get(String key, String def) {
                    String v = mem.get(key);
                    return v == null ? def : v;
                }

                @Override
                public void put(String key, String value) {
                    mem.put(key, value);
                }
            });
            String base = "http://127.0.0.1:" + ss.getLocalPort();
            mem.put(Server.K_URL, base);
            mem.put(Server.K_COOKIE, "ltv_session=active");
            Server.setViaProxy(true);

            LiveSources.LiveSource src = new LiveSources.LiveSource(
                    "l1", "内网GBK", base + "/lan-live.txt", "", false);
            LiveSources.FetchResult res = LiveSources.fetchChannelsResult(src);
            assertTrue(res.ok());
            assertEquals(2, instanceCalls.get()); // /api/live/playlist + /api/proxy both rejected 400 -> fell back direct
            assertEquals(1, res.channels.size());
            assertEquals("重庆卫视", res.channels.get(0).name);
            assertEquals("地方", res.channels.get(0).group);
        } finally {
            ss.close();
        }
    }
}
