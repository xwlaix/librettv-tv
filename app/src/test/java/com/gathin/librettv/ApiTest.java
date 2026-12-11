package com.gathin.librettv;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ApiTest {

    @Test
    public void parseLinesSplitsMultiLinesEpisodesAndAppliesFallbacks() {
        String playUrl = "#第1集$https://cdn1.example.com/1.m3u8##第2集$https://cdn1.example.com/2.m3u8#"
                + "$$$https://cdn2.example.com/single.mp4#$https://cdn2.example.com/leading-dollar.m3u8"
                + "$$$#$$$第1集$https://cdn4.example.com/4.m3u8";
        String playFrom = "云播线路$$$   $$$空线路";

        List<Api.Line> lines = Api.parseLines(playUrl, playFrom);
        assertEquals(3, lines.size());

        Api.Line line1 = lines.get(0);
        assertEquals("云播线路", line1.label);
        assertEquals(2, line1.episodes.size());
        assertEquals("第1集", line1.episodes.get(0)[0]);
        assertEquals("https://cdn1.example.com/1.m3u8", line1.episodes.get(0)[1]);
        assertEquals("第2集", line1.episodes.get(1)[0]);
        assertEquals("https://cdn1.example.com/2.m3u8", line1.episodes.get(1)[1]);

        Api.Line line2 = lines.get(1);
        assertEquals("线路2", line2.label);
        assertEquals(2, line2.episodes.size());
        assertEquals("播放", line2.episodes.get(0)[0]);
        assertEquals("https://cdn2.example.com/single.mp4", line2.episodes.get(0)[1]);
        assertEquals("播放", line2.episodes.get(1)[0]);
        assertEquals("$https://cdn2.example.com/leading-dollar.m3u8", line2.episodes.get(1)[1]);

        // Third segment had only empty episodes ("#"), so it was skipped; fourth segment gets "线路4".
        Api.Line line4 = lines.get(2);
        assertEquals("线路4", line4.label);
        assertEquals(1, line4.episodes.size());
        assertEquals("第1集", line4.episodes.get(0)[0]);
        assertEquals("https://cdn4.example.com/4.m3u8", line4.episodes.get(0)[1]);

        assertTrue(Api.parseLines(null, "线路").isEmpty());
        assertTrue(Api.parseLines("", null).isEmpty());
        List<Api.Line> missingPlayFrom = Api.parseLines("正片$https://a.com/v.m3u8$$$https://b.com/v.mp4", null);
        assertEquals(2, missingPlayFrom.size());
        assertEquals("线路1", missingPlayFrom.get(0).label);
        assertEquals("线路2", missingPlayFrom.get(1).label);
        assertEquals("播放", missingPlayFrom.get(1).episodes.get(0)[0]);
    }

    @Test
    public void looksLikeMediaDetectsVideoExtensionsAndRejectsSharePages() {
        assertTrue(Api.looksLikeMedia("https://cdn.example.com/hls/index.m3u8"));
        assertTrue(Api.looksLikeMedia("https://cdn.example.com/hls/index.M3U8?token=xyz&exp=123"));
        assertTrue(Api.looksLikeMedia("http://cdn.example.com/video/movie.mp4?sign=1"));
        assertTrue(Api.looksLikeMedia("https://cdn.example.com/video/movie.MKV"));
        assertTrue(Api.looksLikeMedia("https://cdn.example.com/live/stream.flv?auth=ok"));
        assertTrue(Api.looksLikeMedia("https://cdn.example.com/seg/001.ts"));
        assertTrue(Api.looksLikeMedia("https://cdn.example.com/clip/sample.MOV#t=10"));

        assertFalse(Api.looksLikeMedia("https://player.example.com/share/abcd1234"));
        assertFalse(Api.looksLikeMedia("https://player.example.com/play.html?id=99"));
        assertFalse(Api.looksLikeMedia(""));
        assertFalse(Api.looksLikeMedia(null));
    }

    @Test
    public void encodeTreeAndApplyTreeRoundTripParentIdsAndParentNames() {
        List<Api.Category> source = new ArrayList<>();
        source.add(category(1, 0, "电影"));
        source.add(category(2, 0, "电视剧"));
        source.add(category(6, 1, "动作片"));
        source.add(category(7, 1, "喜剧片"));
        source.add(category(13, 2, "国产剧"));

        String encoded = Api.encodeTree(source);

        List<Api.Category> flat = new ArrayList<>();
        flat.add(category(1, 0, "电影"));
        flat.add(category(2, 0, "电视剧"));
        flat.add(category(6, 0, "动作片"));
        flat.add(category(7, 0, "喜剧片"));
        flat.add(category(13, 0, "国产剧"));

        Api.applyTree(flat, encoded);

        assertEquals(0, flat.get(0).typePid);
        assertEquals("", flat.get(0).parentName);
        assertEquals(0, flat.get(1).typePid);
        assertEquals("", flat.get(1).parentName);

        assertEquals(1, flat.get(2).typePid);
        assertEquals("电影", flat.get(2).parentName);
        assertEquals(1, flat.get(3).typePid);
        assertEquals("电影", flat.get(3).parentName);
        assertEquals(2, flat.get(4).typePid);
        assertEquals("电视剧", flat.get(4).parentName);
    }

    @Test
    public void normalizeTitleStripsWhitespacePunctuationSymbolsAndLowercases() {
        assertEquals("", Api.normalizeTitle(null));
        assertEquals("", Api.normalizeTitle("   "));
        assertEquals("庆余年第二季2024", Api.normalizeTitle("庆余年：第二季！（2024）"));
        assertEquals("spidermannowayhome", Api.normalizeTitle("Spider-Man: No Way Home!"));
        assertEquals("abc123", Api.normalizeTitle(" A·B《C》+1=2￥3 \t\n"));
    }

    @Test
    public void encodeAndDecodeMirrorsRoundTripAllFieldsAndCapAt25() {
        assertEquals("", Api.encodeMirrors(null));
        assertEquals("", Api.encodeMirrors(new ArrayList<>()));
        assertTrue(Api.decodeMirrors(null).isEmpty());
        assertTrue(Api.decodeMirrors("").isEmpty());
        assertTrue(Api.decodeMirrors("{bad-json").isEmpty());

        Api.Movie m1 = new Api.Movie();
        m1.id = "101";
        m1.name = "庆余年";
        m1.pic = "https://img.example.com/101.jpg";
        m1.content = "简介内容";
        m1.year = "2024";
        m1.area = "大陆";
        m1.type = "古装";
        m1.remarks = "更新至36集";
        m1.playUrl = "第1集$https://cdn.example.com/1.m3u8";
        m1.playFrom = "云播";
        m1.sourceKey = "src_a";
        m1.sourceName = "主源A";
        m1.sourceUrl = "https://a.example.com/api.php/provide/vod";
        m1.director = "孙皓";
        m1.actor = "张若昀";

        Api.Movie m2 = new Api.Movie();
        m2.id = "102";
        m2.name = null;
        m2.sourceKey = "src_b";

        List<Api.Movie> input = new ArrayList<>();
        input.add(m1);
        input.add(null);
        input.add(m2);

        String encoded = Api.encodeMirrors(input);
        List<Api.Movie> decoded = Api.decodeMirrors(encoded);
        assertEquals(2, decoded.size());

        Api.Movie d1 = decoded.get(0);
        assertEquals("101", d1.id);
        assertEquals("庆余年", d1.name);
        assertEquals("https://img.example.com/101.jpg", d1.pic);
        assertEquals("简介内容", d1.content);
        assertEquals("2024", d1.year);
        assertEquals("大陆", d1.area);
        assertEquals("古装", d1.type);
        assertEquals("更新至36集", d1.remarks);
        assertEquals("第1集$https://cdn.example.com/1.m3u8", d1.playUrl);
        assertEquals("云播", d1.playFrom);
        assertEquals("src_a", d1.sourceKey);
        assertEquals("主源A", d1.sourceName);
        assertEquals("https://a.example.com/api.php/provide/vod", d1.sourceUrl);
        assertEquals("孙皓", d1.director);
        assertEquals("张若昀", d1.actor);

        Api.Movie d2 = decoded.get(1);
        assertEquals("102", d2.id);
        assertEquals("", d2.name);
        assertEquals("src_b", d2.sourceKey);

        List<Api.Movie> thirty = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            Api.Movie m = new Api.Movie();
            m.id = String.valueOf(i);
            m.name = "片名" + i;
            thirty.add(m);
        }
        List<Api.Movie> capped = Api.decodeMirrors(Api.encodeMirrors(thirty));
        assertEquals(25, capped.size());
        assertEquals("24", capped.get(24).id);
    }

    @Test
    public void parseAggregateSearchMapsEnvIndicesMissingKeysAndSourceUrl() {
        List<Sources.Source> reqSources = Arrays.asList(
                new Sources.Source("k_zero", "零号源", "https://s0.example.com", false, "", true),
                new Sources.Source("k_one", "一号源", "https://s1.example.com/api.php/provide/vod", false, "", true),
                new Sources.Source("k_two", "二号源", "https://s2.example.com/api.php/provide/vod", false, "", true)
        );
        String json = "{\n"
                + "  \"list\": [\n"
                + "    {\"vodId\": \"10\", \"name\": \"三体\", \"sourceKey\": \"env_0\", \"sourceName\": \"零号源\", \"sourceUrl\": \"https://s0.example.com/api.php/provide/vod\", \"remarks\": \"全30集\"},\n"
                + "    {\"vodId\": \"20\", \"name\": \"三体\", \"sourceKey\": \"\", \"sourceName\": \"野生源\", \"sourceUrl\": \"https://ext.example.com/api.php/provide/vod\"}\n"
                + "  ],\n"
                + "  \"failures\": [\n"
                + "    {\"sourceKey\": \"env_1\", \"error\": \"timeout\", \"timedOut\": true},\n"
                + "    {\"error\": \"unknown-source-failure\"}\n"
                + "  ]\n"
                + "}";

        Api.AggregateResult res = Api.parseAggregateSearch(json, reqSources);
        assertTrue(res.ok);
        assertEquals(2, res.items.size());
        assertEquals("k_zero", res.items.get(0).sourceKey);
        assertEquals("三体", res.items.get(0).name);
        assertEquals("全30集", res.items.get(0).remarks);

        assertEquals(Sources.urlKeyOf("https://ext.example.com/api.php/provide/vod"), res.items.get(1).sourceKey);
        assertEquals("https://ext.example.com/api.php/provide/vod", res.items.get(1).sourceUrl);

        assertEquals(2, res.failedCount);
        assertTrue(res.failedSourceKeys.contains("k_one"));
        assertEquals(1, res.failedSourceKeys.size());
    }

    @Test
    public void parseInstanceDetailExtractsEpisodesAndVideoInfoMetadata() {
        Sources.Source src = new Sources.Source("k1", "测试源", "https://s1.example.com", false, "", true);
        String json = "{\n"
                + "  \"episodes\": [\"https://cdn.example.com/ep1.m3u8\", \"第2集加长$https://cdn.example.com/ep2.m3u8\"],\n"
                + "  \"videoInfo\": {\n"
                + "    \"title\": \"繁花\",\n"
                + "    \"cover\": \"https://img.example.com/fh.jpg\",\n"
                + "    \"desc\": \"九十年代上海故事\",\n"
                + "    \"director\": \"王家卫\",\n"
                + "    \"actor\": \"胡歌 / 马伊琍\",\n"
                + "    \"year\": \"2023\",\n"
                + "    \"area\": \"大陆\",\n"
                + "    \"typeName\": \"剧情\",\n"
                + "    \"remarks\": \"全30集\"\n"
                + "  }\n"
                + "}";

        Api.Movie m = Api.parseInstanceDetail(json, src, "889");
        assertNotNull(m);
        assertEquals("繁花", m.name);
        assertEquals("https://img.example.com/fh.jpg", m.pic);
        assertEquals("九十年代上海故事", m.content);
        assertEquals("王家卫", m.director);
        assertEquals("胡歌 / 马伊琍", m.actor);
        assertEquals("2023", m.year);

        List<Api.Line> lines = Api.parseLines(m.playUrl, m.playFrom);
        assertEquals(1, lines.size());
        assertEquals("测试源", lines.get(0).label);
        assertEquals(2, lines.get(0).episodes.size());
        assertEquals("第1集", lines.get(0).episodes.get(0)[0]);
        assertEquals("https://cdn.example.com/ep1.m3u8", lines.get(0).episodes.get(0)[1]);
        assertEquals("第2集加长", lines.get(0).episodes.get(1)[0]);
        assertEquals("https://cdn.example.com/ep2.m3u8", lines.get(0).episodes.get(1)[1]);
    }

    private static Api.Category category(int id, int pid, String name) {
        Api.Category c = new Api.Category();
        c.typeId = id;
        c.typePid = pid;
        c.typeName = name;
        return c;
    }
}
