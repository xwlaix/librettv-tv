package com.gathin.librettv;

import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LiveSourcesTest {

    @After
    public void tearDown() {
        LiveSources.apply(Collections.emptyList(), Collections.emptyList());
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
}
