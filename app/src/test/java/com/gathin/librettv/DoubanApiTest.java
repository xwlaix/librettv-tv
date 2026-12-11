package com.gathin.librettv;

import org.junit.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DoubanApiTest {

    @Test
    public void parseSubjectsParsesValidItemsAndFiltersEmptyTitles() {
        String json = "{\n"
                + "  \"subjects\": [\n"
                + "    {\n"
                + "      \"id\": \"36282639\",\n"
                + "      \"title\": \"庆余年 第二季\",\n"
                + "      \"rate\": \"7.3\",\n"
                + "      \"cover\": \"https://img.example.com/qyn2.jpg\",\n"
                + "      \"episodes_info\": \"更新至36集\",\n"
                + "      \"is_new\": true\n"
                + "    },\n"
                + "    {\n"
                + "      \"id\": \"10001\",\n"
                + "      \"title\": \"   \",\n"
                + "      \"rate\": \"8.0\"\n"
                + "    },\n"
                + "    {\n"
                + "      \"id\": \"10002\",\n"
                + "      \"title\": null,\n"
                + "      \"rate\": \"6.5\"\n"
                + "    },\n"
                + "    {\n"
                + "      \"id\": \"26752088\",\n"
                + "      \"title\": \"我不是药神\",\n"
                + "      \"rate\": null,\n"
                + "      \"cover\": \"https://img.example.com/yaoshen.jpg\",\n"
                + "      \"is_new\": false\n"
                + "    }\n"
                + "  ]\n"
                + "}";

        List<DoubanApi.Item> items = DoubanApi.parseSubjects(json);
        assertEquals(2, items.size());

        DoubanApi.Item first = items.get(0);
        assertEquals("36282639", first.id);
        assertEquals("庆余年 第二季", first.title);
        assertEquals("7.3", first.rate);
        assertEquals("https://img.example.com/qyn2.jpg", first.cover);
        assertEquals("更新至36集", first.episodesInfo);
        assertTrue(first.isNew);

        DoubanApi.Item second = items.get(1);
        assertEquals("26752088", second.id);
        assertEquals("我不是药神", second.title);
        assertEquals("", second.rate);
        assertEquals("https://img.example.com/yaoshen.jpg", second.cover);
        assertEquals("", second.episodesInfo);
        assertFalse(second.isNew);
    }

    @Test
    public void parseSubjectsReturnsEmptyListOnInvalidOrMissingJson() {
        assertTrue(DoubanApi.parseSubjects(null).isEmpty());
        assertTrue(DoubanApi.parseSubjects("").isEmpty());
        assertTrue(DoubanApi.parseSubjects("   ").isEmpty());
        assertTrue(DoubanApi.parseSubjects("{invalid-json").isEmpty());
        assertTrue(DoubanApi.parseSubjects("[]").isEmpty());
        assertTrue(DoubanApi.parseSubjects("{\"other\":[]}").isEmpty());
    }

    @Test
    public void parseSubjectsSupportsInstanceApiDoubanItemsSchema() {
        String json = "{\n"
                + "  \"items\": [\n"
                + "    {\"id\": \"1292052\", \"title\": \"肖申克的救赎\", \"cover\": \"https://img.example.com/shaw.jpg\", \"rating\": \"9.7\", \"isTv\": false},\n"
                + "    {\"id\": \"35465232\", \"title\": \"漫长的季节\", \"cover\": \"https://img.example.com/season.jpg\", \"rating\": \"9.4\", \"episodesInfo\": \"全12集\", \"isNew\": true}\n"
                + "  ]\n"
                + "}";
        List<DoubanApi.Item> items = DoubanApi.parseSubjects(json);
        assertEquals(2, items.size());
        assertEquals("肖申克的救赎", items.get(0).title);
        assertEquals("9.7", items.get(0).rate);
        assertEquals("全12集", items.get(1).episodesInfo);
        assertTrue(items.get(1).isNew);
    }

    @Test
    public void decodeGbkAndUtf8SupportCheck() {
        // Quick sanity check that GBK charset is available for LiveSources fallback in the same JVM.
        Charset gbk = Charset.forName("GBK");
        assertEquals("中文", new String("中文".getBytes(gbk), gbk));
        assertEquals("UTF-8", StandardCharsets.UTF_8.name());
    }
}
