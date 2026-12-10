package com.gathin.librettv;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SourcesTest {

    @After
    public void tearDown() {
        Sources.apply(null, false);
    }

    @Test
    public void vodUrlHandlesBareOriginFullPathAndExistingAcParam() {
        Sources.Source bare = new Sources.Source("k1", "Bare", "https://example.com", false, "", false);
        assertEquals("https://example.com/api.php/provide/vod/?ac=videolist&pg=1",
                bare.vodUrl("ac=videolist&pg=1"));

        Sources.Source full = new Sources.Source("k2", "Full", "https://example.com/api.php/provide/vod", false, "", true);
        assertEquals("https://example.com/api.php/provide/vod?ac=videolist&pg=1",
                full.vodUrl("ac=videolist&pg=1"));

        Sources.Source withAcAndExtra = new Sources.Source(
                "k3", "Query", "https://example.com/api.php/provide/vod?ac=list&foo=bar", false, "", true);
        assertEquals("https://example.com/api.php/provide/vod?foo=bar&ac=videolist&pg=2",
                withAcAndExtra.vodUrl("ac=videolist&pg=2"));

        Sources.Source withOnlyAc = new Sources.Source(
                "k4", "OnlyAc", "https://example.com/api.php/provide/vod?ac=list", false, "", true);
        assertEquals("https://example.com/api.php/provide/vod?ac=list",
                withOnlyAc.vodUrl("ac=list"));
    }

    @Test
    public void parseFiltersInvalidUrlsDefaultsNameToHostAndPreservesFields() throws Exception {
        JSONArray arr = new JSONArray()
                .put(JSONObject.NULL)
                .put(new JSONObject().put("name", "InvalidFtp").put("url", "ftp://bad.example.com/vod"))
                .put(new JSONObject().put("name", "Blank").put("url", "   "))
                .put(new JSONObject().put("name", "").put("url", "https://sub.example.com:8443/api.php/provide/vod"))
                .put(new JSONObject()
                        .put("name", "CustomAdult")
                        .put("url", " http://adult.example.com/api.php/provide/vod ")
                        .put("isAdult", true)
                        .put("detail", "https://adult.example.com/detail"));

        List<Sources.Source> parsed = Sources.parse(arr);
        assertEquals(2, parsed.size());

        Sources.Source first = parsed.get(0);
        assertEquals("sub.example.com", first.name);
        assertEquals("https://sub.example.com:8443/api.php/provide/vod", first.api);
        assertFalse(first.adult);
        assertEquals("", first.detail);
        assertTrue(first.remote);
        assertTrue(first.key.startsWith("r_"));

        Sources.Source second = parsed.get(1);
        assertEquals("CustomAdult", second.name);
        assertEquals("http://adult.example.com/api.php/provide/vod", second.api);
        assertTrue(second.adult);
        assertEquals("https://adult.example.com/detail", second.detail);
        assertTrue(second.remote);
    }

    @Test
    public void parseSubscriptionSupportsArraysSourcesObjectTvboxSitesAndDirtyJson() throws Exception {
        // 1. Bare array with enabled=false filtering and baseUrl fallback
        String bareArray = "[\n"
                + "  {\"name\": \"Arr1\", \"url\": \"https://arr1.example.com/api.php/provide/vod\"},\n"
                + "  {\"name\": \"Disabled\", \"url\": \"https://disabled.example.com\", \"enabled\": false},\n"
                + "  {\"name\": \"BaseUrl\", \"baseUrl\": \"https://arr2.example.com/api.php/provide/vod\", \"isAdult\": true}\n"
                + "]";
        List<Sources.Source> fromArr = Sources.parseSubscription(bareArray);
        assertEquals(2, fromArr.size());
        assertEquals("Arr1", fromArr.get(0).name);
        assertEquals("BaseUrl", fromArr.get(1).name);
        assertTrue(fromArr.get(1).adult);

        // 2. Object containing "sources"
        String sourcesObj = "{\"sources\": [{\"name\": \"Obj1\", \"url\": \"https://obj1.example.com\"}]}";
        List<Sources.Source> fromObj = Sources.parseSubscription(sourcesObj);
        assertEquals(1, fromObj.size());
        assertEquals("Obj1", fromObj.get(0).name);

        // 3. TVBOX sites with comments (preserving https://), control chars in string, and trailing commas
        String dirtyTvbox = "\uFEFF{\n"
                + "  // single line comment before sites\n"
                + "  \"sites\": [\n"
                + "    /* block comment */\n"
                + "    {\"name\": \"ValidType1\", \"type\": 1, \"api\": \"https://cms1.example.com/api.php/provide/vod\", \"searchable\": 1},\n"
                + "    {\"name\": \"Line\nBreak\tCtrl\", \"type\": 0, \"api\": \"https://cms2.example.com/api.php/provide/vod\"},\n"
                + "    {\"name\": \"SkipType3\", \"type\": 3, \"api\": \"https://skip3.example.com/api.php/provide/vod\"},\n"
                + "    {\"name\": \"SkipCsp\", \"type\": 1, \"api\": \"csp_AppYsV2\"},\n"
                + "    {\"name\": \"SkipJar\", \"type\": 1, \"api\": \"https://cdn.example.com/spider.jar\"},\n"
                + "    {\"name\": \"SkipJs\", \"type\": 1, \"api\": \"https://cdn.example.com/spider.js?v=1\"},\n"
                + "    {\"name\": \"SkipPy\", \"type\": 1, \"api\": \"https://cdn.example.com/spider.py#hash\"},\n"
                + "    {\"name\": \"SkipUnsearchable\", \"type\": 1, \"api\": \"https://unsearch.example.com/api.php/provide/vod\", \"searchable\": 0},\n"
                + "  ],\n"
                + "}";
        List<Sources.Source> fromTvbox = Sources.parseSubscription(dirtyTvbox);
        assertEquals(2, fromTvbox.size());
        assertEquals("ValidType1", fromTvbox.get(0).name);
        assertEquals("https://cms1.example.com/api.php/provide/vod", fromTvbox.get(0).api);
        assertEquals("Line\nBreak\tCtrl", fromTvbox.get(1).name);
        assertEquals("https://cms2.example.com/api.php/provide/vod", fromTvbox.get(1).api);
    }

    @Test
    public void applyMergesBuiltinDedupingByApiOrUsesRemoteOnlyOrFallsBackToBuiltin() {
        int builtinCount = Sources.builtinSize();
        // Matches built-in "bfzy" ("https://bfzyapi.com") case-insensitively plus one brand new source.
        List<Sources.Source> remote = Arrays.asList(
                new Sources.Source("r_dup", "远程暴风", "HTTPS://BFZYAPI.COM", false, "", true),
                new Sources.Source("r_new", "新远程源", "https://new-remote.example.com/api.php/provide/vod", true, "", true)
        );

        Sources.apply(remote, true);
        assertEquals(builtinCount + 1, Sources.ALL.size());
        assertEquals("r_dup", Sources.ALL.get(0).key);
        assertEquals("r_new", Sources.ALL.get(1).key);
        int bfzyOccurrences = 0;
        for (Sources.Source s : Sources.ALL) {
            if ("https://bfzyapi.com".equalsIgnoreCase(s.api)) {
                bfzyOccurrences++;
            }
        }
        assertEquals(1, bfzyOccurrences);
        assertFalse(Sources.isBuiltinOnly());

        Sources.apply(remote, false);
        assertEquals(2, Sources.ALL.size());
        assertEquals(1, Sources.NORMAL.size());
        assertEquals(1, Sources.ADULT.size());
        assertFalse(Sources.isBuiltinOnly());

        Sources.apply(Collections.emptyList(), true);
        assertEquals(builtinCount, Sources.ALL.size());
        assertTrue(Sources.isBuiltinOnly());

        Sources.apply(null, false);
        assertEquals(builtinCount, Sources.ALL.size());
        assertTrue(Sources.isBuiltinOnly());
    }

    @Test
    public void concurrentApplyAndReadsDoNotThrowConcurrentModificationException() throws Exception {
        List<Sources.Source> remoteA = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            remoteA.add(new Sources.Source("ra_" + i, "RemoteA" + i, "https://a" + i + ".example.com", i % 3 == 0, "", true));
        }
        List<Sources.Source> remoteB = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            remoteB.add(new Sources.Source("rb_" + i, "RemoteB" + i, "https://b" + i + ".example.com", false, "", true));
        }

        int readerCount = 4;
        ExecutorService pool = Executors.newFixedThreadPool(readerCount + 1);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        try {
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 300 && !stop.get(); i++) {
                        int mode = i % 3;
                        if (mode == 0) {
                            Sources.apply(remoteA, true);
                        } else if (mode == 1) {
                            Sources.apply(remoteB, false);
                        } else {
                            Sources.apply(null, false);
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    stop.set(true);
                }
            });

            for (int r = 0; r < readerCount; r++) {
                final int idx = r;
                pool.submit(() -> {
                    try {
                        start.await();
                        while (!stop.get()) {
                            List<Sources.Source> snapshot = Sources.ALL;
                            for (Sources.Source s : snapshot) {
                                assertNotNull(s.key);
                            }
                            Sources.byKey("ra_" + (idx % 15));
                            Sources.byKey("dyttzy");
                        }
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                        stop.set(true);
                    }
                });
            }

            start.countDown();
            pool.shutdown();
            assertTrue("Concurrent test timed out", pool.awaitTermination(15, TimeUnit.SECONDS));
            assertNull("Unexpected concurrent exception: " + failure.get(), failure.get());
        } finally {
            stop.set(true);
            pool.shutdownNow();
        }
    }
}
