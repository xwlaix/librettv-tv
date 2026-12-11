package com.gathin.librettv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Talks to the Mac CMS collectors of {@link Sources}, directly or through the LibreTV instance. */
public final class Api {

    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/122.0.0.0 Safari/537.36";

    private static final String JSON_ACCEPT = "application/json, text/plain, */*";

    public static final class Movie {
        public String id = "";
        public String name = "";
        public String pic = "";
        public String content = "";
        public String year = "";
        public String area = "";
        public String type = "";
        public String remarks = "";
        public String playUrl = "";
        public String playFrom = "";
        public String sourceKey = "";
        public String sourceName = "";
        public String sourceUrl = "";
        public String director = "";
        public String actor = "";
        /** The collector's own category of this title, e.g. 电影 / 动作片. */
        public String typeName = "";
        public int typeId = 0;
        /** The group the category belongs to, as the collector reports it in {@code type_id_1}. */
        public int parentTypeId = 0;
        public final List<Movie> mirrors = new ArrayList<>();
    }

    private static final int MAX_ENCODED_MIRRORS = 25;

    public static String normalizeTitle(String s) {
        return s == null ? "" : s.replaceAll("[\\s\\p{P}\\p{S}]", "").toLowerCase(java.util.Locale.ROOT);
    }

    /** Encodes up to {@value #MAX_ENCODED_MIRRORS} mirror entries into a compact JSON array for Intent passing. */
    public static String encodeMirrors(List<Movie> list) {
        if (list == null || list.isEmpty()) {
            return "";
        }
        try {
            JSONArray arr = new JSONArray();
            for (Movie m : list) {
                if (m == null) {
                    continue;
                }
                if (arr.length() >= MAX_ENCODED_MIRRORS) {
                    break;
                }
                JSONObject o = new JSONObject();
                o.put("id", nonNull(m.id));
                o.put("name", nonNull(m.name));
                o.put("pic", nonNull(m.pic));
                o.put("content", nonNull(m.content));
                o.put("year", nonNull(m.year));
                o.put("area", nonNull(m.area));
                o.put("type", nonNull(m.type));
                o.put("remarks", nonNull(m.remarks));
                o.put("playUrl", nonNull(m.playUrl));
                o.put("playFrom", nonNull(m.playFrom));
                o.put("sourceKey", nonNull(m.sourceKey));
                o.put("sourceName", nonNull(m.sourceName));
                o.put("sourceUrl", nonNull(m.sourceUrl));
                o.put("director", nonNull(m.director));
                o.put("actor", nonNull(m.actor));
                arr.put(o);
            }
            return arr.length() == 0 ? "" : arr.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Decodes a mirror list previously produced by {@link #encodeMirrors(List)}. */
    public static List<Movie> decodeMirrors(String json) {
        List<Movie> out = new ArrayList<>();
        if (json == null || json.isEmpty()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Movie m = new Movie();
                m.id = optStr(o, "id");
                m.name = optStr(o, "name");
                m.pic = optStr(o, "pic");
                m.content = optStr(o, "content");
                m.year = optStr(o, "year");
                m.area = optStr(o, "area");
                m.type = optStr(o, "type");
                m.remarks = optStr(o, "remarks");
                m.playUrl = optStr(o, "playUrl");
                m.playFrom = optStr(o, "playFrom");
                m.sourceKey = optStr(o, "sourceKey");
                m.sourceName = optStr(o, "sourceName");
                m.sourceUrl = optStr(o, "sourceUrl");
                m.director = optStr(o, "director");
                m.actor = optStr(o, "actor");
                out.add(m);
            }
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
        return out;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String optStr(JSONObject o, String key) {
        return o.isNull(key) ? "" : o.optString(key, "");
    }

    /** One entry of a collector's category tree. */
    public static final class Category {
        public int typeId;
        public int typePid;
        public String typeName = "";
        /** The name of the parent category, empty for a top level one. */
        public String parentName = "";
    }

    private Api() {
    }

    /** One page of a collector's catalogue or search result. */
    public static final class Page {
        public final List<Movie> items = new ArrayList<>();
        public int page = 1;
        public int pageCount = 1;
        public int total = 0;
        /** The collector could not be reached, as opposed to having nothing to show. */
        public boolean failed;
        /** What went wrong when the request never got an answer, empty otherwise. */
        public String error = "";
        /** The HTTP status the collector (or the instance on its behalf) answered with. */
        public int httpCode;
    }

    public static List<Movie> search(Sources.Source s, String keyword) {
        return searchPage(s, keyword, 1).items;
    }

    /** The collector's own list page, used as the "推荐" shelf when nothing is searched for. */
    public static List<Movie> list(Sources.Source s) {
        return catalogue(s, 1).items;
    }

    /** Page {@code pg} of the collector's whole catalogue. */
    public static Page catalogue(Sources.Source s, int pg) {
        return fetchPage(s, "", pg);
    }

    /** Page {@code pg} of the collector's hits for {@code keyword}. */
    public static Page searchPage(Sources.Source s, String keyword, int pg) {
        try {
            return fetchPage(s, "&wd=" + URLEncoder.encode(keyword, "UTF-8"), pg);
        } catch (Exception e) {
            return new Page();
        }
    }

    /** Page {@code pg} of one category of the collector. */
    public static Page categoryPage(Sources.Source s, int typeId, int pg) {
        return fetchPage(s, "&t=" + typeId, pg);
    }

    /**
     * The collector's category tree. Mac CMS answers {@code ?ac=list} with a {@code class} array
     * whose entries carry {@code type_id}, {@code type_pid} and {@code type_name}; the top level
     * ones have a parent of 0.
     */
    public static List<Category> classes(Sources.Source s) {
        List<Category> out = new ArrayList<>();
        try {
            Server.Resp r = Server.fetch(s.vodUrl("ac=list"), s.origin() + "/", JSON_ACCEPT);
            if (!r.ok()) {
                return out;
            }
            JSONObject obj = new JSONObject(r.body);
            JSONArray arr = obj.optJSONArray("class");
            if (arr == null) {
                return out;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                Category c = new Category();
                c.typeId = num(it.optString("type_id"), 0);
                c.typePid = num(it.optString("type_pid"), 0);
                c.typeName = it.optString("type_name");
                if (!c.typeName.isEmpty() && c.typeId > 0) {
                    out.add(c);
                }
            }
            fillParentNames(out);
        } catch (Exception e) {
            // A collector that cannot be reached simply has no categories.
        }
        return out;
    }

    /** Gives every category the name of its parent, once the parents are known. */
    private static void fillParentNames(List<Category> cats) {
        for (Category c : cats) {
            for (Category p : cats) {
                if (c.typePid != 0 && c.typePid == p.typeId) {
                    c.parentName = p.typeName;
                    break;
                }
            }
        }
    }

    /**
     * Some collectors publish a flat category list: every entry looks like a top level one, yet
     * their titles carry the leaf category in {@code type_id} and the group in {@code type_id_1}.
     * Asking the collector for one title of every category is the only way to learn which leaves
     * belong to which group, so the whole tree costs one request per category.
     */
    public static void resolveParents(Sources.Source s, List<Category> cats) {
        if (s == null || cats == null || cats.isEmpty()) {
            return;
        }
        ExecutorService es = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (final Category c : cats) {
                futures.add(es.submit(() -> {
                    Page p = categoryPage(s, c.typeId, 1);
                    for (Movie m : p.items) {
                        if (m.parentTypeId > 0 && m.parentTypeId != c.typeId) {
                            return m.parentTypeId;
                        }
                    }
                    return 0;
                }));
            }
            es.shutdown();
            for (int i = 0; i < cats.size() && i < futures.size(); i++) {
                try {
                    int parent = futures.get(i).get(15, java.util.concurrent.TimeUnit.SECONDS);
                    if (parent > 0) {
                        cats.get(i).typePid = parent;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception ignored) {
                    // A category the collector would not answer for stays a top level one.
                }
            }
        } finally {
            es.shutdownNow();
        }
        fillParentNames(cats);
    }

    /** The parent of every category as JSON, so a flat collector is only probed once. */
    public static String encodeTree(List<Category> cats) {
        JSONArray arr = new JSONArray();
        for (Category c : cats) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", c.typeId);
                o.put("pid", c.typePid);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        return arr.toString();
    }

    /** Restores a tree that {@link #encodeTree} wrote. */
    public static void applyTree(List<Category> cats, String json) {
        if (json == null || json.isEmpty()) {
            return;
        }
        try {
            JSONArray arr = new JSONArray(json);
            Map<Integer, Integer> pids = new HashMap<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    pids.put(o.optInt("id"), o.optInt("pid"));
                }
            }
            for (Category c : cats) {
                Integer pid = pids.get(c.typeId);
                if (pid != null) {
                    c.typePid = pid;
                }
            }
            fillParentNames(cats);
        } catch (Exception ignored) {
        }
    }

    /** Result of a single-roundtrip {@code POST /api/search} instance aggregation call. */
    public static final class AggregateResult {
        public boolean ok;
        public final List<Movie> items = new ArrayList<>();
        public int failedCount;
        public final Set<String> failedSourceKeys = new LinkedHashSet<>();
        public final Set<String> succeededSourceKeys = new LinkedHashSet<>();
    }

    private static final int AGGREGATE_MAX_SOURCES = 50;

    /**
     * Searches all given {@code sources} via a single {@code POST /api/search} call to the
     * LibreTV instance. Returns {@code ok = false} when the endpoint is unavailable so callers can
     * fall back to per-source collector requests cleanly.
     */
    public static AggregateResult aggregateSearch(String keyword, List<Sources.Source> sources) {
        AggregateResult out = new AggregateResult();
        if (keyword == null || keyword.trim().isEmpty() || sources == null || sources.isEmpty()) {
            return out;
        }
        try {
            List<Sources.Source> bounded = sources.size() > AGGREGATE_MAX_SOURCES
                    ? sources.subList(0, AGGREGATE_MAX_SOURCES)
                    : sources;
            JSONArray srcArr = new JSONArray();
            boolean filterAdult = true;
            for (Sources.Source s : bounded) {
                if (s == null) {
                    continue;
                }
                if (s.adult) {
                    filterAdult = false;
                }
                srcArr.put(toSourceJson(s));
            }
            if (srcArr.length() == 0) {
                return out;
            }
            JSONObject payload = new JSONObject();
            payload.put("wd", keyword.trim());
            payload.put("sources", srcArr);
            payload.put("filterAdult", filterAdult);
            Server.Resp r = Server.postAuthed("/api/search", payload.toString());
            if (!r.ok()) {
                return out;
            }
            return parseAggregateSearch(r.body, bounded);
        } catch (Exception ignored) {
            return out;
        }
    }

    static AggregateResult parseAggregateSearch(String json, List<Sources.Source> sources) {
        AggregateResult out = new AggregateResult();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        try {
            JSONObject obj = new JSONObject(json);
            if (!obj.has("list") || obj.isNull("list")) {
                return out;
            }
            JSONArray list = obj.optJSONArray("list");
            if (list == null) {
                return out;
            }
            Map<String, Sources.Source> byKey = new HashMap<>();
            Map<String, Sources.Source> byUrl = new HashMap<>();
            if (sources != null) {
                for (Sources.Source s : sources) {
                    if (s == null) {
                        continue;
                    }
                    byKey.put(s.key, s);
                    putNormalizedUrl(byUrl, s.vodBase(), s);
                    putNormalizedUrl(byUrl, s.api, s);
                }
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject it = list.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                String title = firstNonEmpty(it, "name", "vod_name");
                if (title.isEmpty()) {
                    continue;
                }
                String rawSourceKey = optStr(it, "sourceKey");
                String rawSourceUrl = optStr(it, "sourceUrl");
                String rawSourceName = optStr(it, "sourceName");
                Sources.Source matched = resolveAggregateSource(rawSourceKey, rawSourceUrl, sources, byKey, byUrl);

                Movie m = new Movie();
                m.id = firstNonEmpty(it, "vodId", "vod_id");
                m.name = title;
                m.pic = firstNonEmpty(it, "pic", "vod_pic");
                m.typeName = firstNonEmpty(it, "typeName", "type_name");
                m.type = m.typeName;
                m.year = firstNonEmpty(it, "year", "vod_year");
                m.area = firstNonEmpty(it, "area", "vod_area");
                m.remarks = firstNonEmpty(it, "remarks", "vod_remarks");
                m.content = firstNonEmpty(it, "desc", "vod_content");
                m.director = optStr(it, "director");
                m.actor = optStr(it, "actor");
                m.sourceKey = matched != null
                        ? matched.key
                        : (!rawSourceKey.isEmpty() ? rawSourceKey : Sources.urlKeyOf(rawSourceUrl));
                m.sourceName = !rawSourceName.isEmpty()
                        ? rawSourceName
                        : (matched != null ? matched.name : "");
                m.sourceUrl = !rawSourceUrl.isEmpty()
                        ? rawSourceUrl
                        : (matched != null ? matched.vodBase() : "");
                out.items.add(m);
                if (!m.sourceKey.isEmpty()) {
                    out.succeededSourceKeys.add(m.sourceKey);
                }
            }
            JSONArray failures = obj.optJSONArray("failures");
            if (failures != null) {
                for (int i = 0; i < failures.length(); i++) {
                    JSONObject f = failures.optJSONObject(i);
                    if (f == null) {
                        continue;
                    }
                    out.failedCount++;
                    String fk = optStr(f, "sourceKey");
                    if (!fk.isEmpty()) {
                        Sources.Source matched = resolveAggregateSource(fk, "", sources, byKey, byUrl);
                        out.failedSourceKeys.add(matched != null ? matched.key : fk);
                    }
                }
            }
            out.ok = true;
        } catch (Exception ignored) {
            return new AggregateResult();
        }
        return out;
    }

    private static Sources.Source resolveAggregateSource(String rawKey, String rawUrl,
                                                         List<Sources.Source> sources,
                                                         Map<String, Sources.Source> byKey,
                                                         Map<String, Sources.Source> byUrl) {
        if (rawKey != null && !rawKey.isEmpty()) {
            Sources.Source hit = byKey.get(rawKey);
            if (hit != null) {
                return hit;
            }
            if (rawKey.startsWith("env_") && sources != null) {
                int idx = num(rawKey.substring(4), -1);
                if (idx >= 0 && idx < sources.size()) {
                    return sources.get(idx);
                }
            }
        }
        if (rawUrl != null && !rawUrl.isEmpty()) {
            return byUrl.get(normalizeUrlKey(rawUrl));
        }
        return null;
    }

    private static void putNormalizedUrl(Map<String, Sources.Source> map, String url, Sources.Source s) {
        String norm = normalizeUrlKey(url);
        if (!norm.isEmpty() && !map.containsKey(norm)) {
            map.put(norm, s);
        }
    }

    private static String normalizeUrlKey(String url) {
        if (url == null) {
            return "";
        }
        String u = url.trim().toLowerCase(Locale.ROOT);
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    private static String firstNonEmpty(JSONObject o, String primary, String fallback) {
        String v = optStr(o, primary);
        return !v.isEmpty() ? v : optStr(o, fallback);
    }

    private static JSONObject toSourceJson(Sources.Source s) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("key", s.key);
        obj.put("name", s.name);
        obj.put("url", s.vodBase());
        if (!s.detail.isEmpty()) {
            obj.put("detail", s.detail);
        }
        obj.put("isAdult", s.adult);
        return obj;
    }

    /**
     * Loads full details and play episodes for {@code id}, preferring the instance's
     * {@code /api/detail} endpoint when proxying (which also enriches {@code videoInfo} and HTML
     * fallbacks) and falling back to direct Mac CMS {@code ac=videolist}.
     */
    public static List<Movie> detail(Sources.Source s, String id) {
        if (s != null && id != null && !id.trim().isEmpty() && Server.viaProxy() && Server.loggedIn()) {
            Movie inst = fetchInstanceDetail(s, id.trim());
            if (inst != null && !inst.playUrl.isEmpty()) {
                return Collections.singletonList(inst);
            }
        }
        try {
            return fetch(s, "&ids=" + URLEncoder.encode(id, "UTF-8"));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /** Queries {@code /api/detail?id=&source=} even when only {@code videoInfo} enrichment is needed. */
    public static Movie detailInfo(Sources.Source s, String id) {
        if (s == null || id == null || id.trim().isEmpty()) {
            return null;
        }
        return fetchInstanceDetail(s, id.trim());
    }

    private static Movie fetchInstanceDetail(Sources.Source s, String id) {
        try {
            String path = "/api/detail?id=" + URLEncoder.encode(id, "UTF-8")
                    + "&source=" + URLEncoder.encode(toSourceJson(s).toString(), "UTF-8");
            Server.Resp r = Server.get(path);
            if (!r.ok()) {
                return null;
            }
            return parseInstanceDetail(r.body, s, id);
        } catch (Exception ignored) {
            return null;
        }
    }

    static Movie parseInstanceDetail(String json, Sources.Source s, String id) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(json);
            Movie m = new Movie();
            m.id = id == null ? "" : id;
            m.sourceKey = s != null ? s.key : "";
            m.sourceName = s != null ? s.name : "";
            m.sourceUrl = s != null ? s.vodBase() : "";

            JSONObject info = obj.optJSONObject("videoInfo");
            boolean hasInfo = false;
            if (info != null) {
                m.name = optStr(info, "title");
                m.pic = optStr(info, "cover");
                m.content = optStr(info, "desc");
                m.typeName = optStr(info, "typeName");
                m.type = m.typeName;
                m.year = optStr(info, "year");
                m.area = optStr(info, "area");
                m.director = optStr(info, "director");
                m.actor = optStr(info, "actor");
                m.remarks = optStr(info, "remarks");
                String infoUrl = optStr(info, "sourceUrl");
                if (!infoUrl.isEmpty()) {
                    m.sourceUrl = infoUrl;
                }
                if (m.sourceKey.isEmpty()) {
                    m.sourceKey = optStr(info, "sourceKey");
                }
                if (m.sourceName.isEmpty()) {
                    m.sourceName = optStr(info, "sourceName");
                }
                hasInfo = !m.name.isEmpty() || !m.content.isEmpty() || !m.pic.isEmpty()
                        || !m.director.isEmpty() || !m.actor.isEmpty();
            }

            JSONArray eps = obj.optJSONArray("episodes");
            if (eps != null && eps.length() > 0) {
                StringBuilder playBuf = new StringBuilder();
                int len = eps.length();
                for (int i = 0; i < len; i++) {
                    Object entry = eps.opt(i);
                    String epLabel = "";
                    String epUrl = "";
                    if (entry instanceof String) {
                        String raw = ((String) entry).trim();
                        int sep = raw.indexOf('$');
                        if (sep > 0 && raw.substring(sep + 1).startsWith("http")) {
                            epLabel = raw.substring(0, sep).trim();
                            epUrl = raw.substring(sep + 1).trim();
                        } else {
                            epUrl = raw;
                        }
                    } else if (entry instanceof JSONObject) {
                        JSONObject epObj = (JSONObject) entry;
                        epLabel = firstNonEmpty(epObj, "name", "title");
                        epUrl = optStr(epObj, "url");
                    }
                    if (!epUrl.startsWith("http://") && !epUrl.startsWith("https://")) {
                        continue;
                    }
                    if (epLabel.isEmpty()) {
                        epLabel = len == 1 ? "正片" : ("第" + (i + 1) + "集");
                    }
                    if (playBuf.length() > 0) {
                        playBuf.append('#');
                    }
                    playBuf.append(epLabel).append('$').append(epUrl);
                }
                if (playBuf.length() > 0) {
                    m.playUrl = playBuf.toString();
                    m.playFrom = !m.sourceName.isEmpty() ? m.sourceName : "默认线路";
                }
            }
            if (m.playUrl.isEmpty()) {
                m.playUrl = optStr(obj, "vod_play_url");
                m.playFrom = optStr(obj, "vod_play_from");
            }
            return (!m.playUrl.isEmpty() || hasInfo) ? m : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static List<Movie> fetch(Sources.Source s, String extra) {
        return fetchPage(s, extra, 1).items;
    }

    private static Page fetchPage(Sources.Source s, String extra, int pg) {
        Page page = new Page();
        page.page = pg;
        List<Movie> out = page.items;
        String url = s.vodUrl("ac=videolist" + extra + "&pg=" + pg);
        try {
            Server.Resp r = Server.fetch(url, s.origin() + "/", JSON_ACCEPT);
            page.httpCode = r.code;
            if (r.error != null) {
                page.failed = true;
                page.error = r.error;
                return page;
            }
            if (r.code < 200 || r.code >= 300) {
                page.failed = true;
                return page;
            }
            JSONObject obj = new JSONObject(r.body);
            page.page = num(obj.optString("page"), pg);
            page.pageCount = num(obj.optString("pagecount"), 1);
            page.total = num(obj.optString("total"), 0);
            JSONArray list = obj.optJSONArray("list");
            if (list == null) {
                return page;
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject it = list.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                Movie m = new Movie();
                m.id = it.optString("vod_id");
                m.name = it.optString("vod_name");
                m.pic = it.optString("vod_pic");
                m.content = it.optString("vod_content");
                m.year = it.optString("vod_year");
                m.area = it.optString("vod_area");
                m.type = it.optString("vod_class");
                m.remarks = it.optString("vod_remarks");
                m.playUrl = it.optString("vod_play_url");
                m.playFrom = it.optString("vod_play_from");
                m.sourceKey = s.key;
                m.sourceName = s.name;
                m.sourceUrl = s.vodBase();
                m.director = it.optString("vod_director");
                m.actor = it.optString("vod_actor");
                m.typeId = num(it.optString("type_id"), 0);
                m.typeName = it.optString("type_name");
                m.parentTypeId = num(it.optString("type_id_1"), 0);
                if (!m.name.isEmpty()) {
                    out.add(m);
                }
            }
        } catch (Exception e) {
            // A dead or slow collector must not take the whole search down.
            page.failed = true;
        }
        return page;
    }

    private static int num(String s, int fallback) {
        try {
            return s == null || s.trim().isEmpty() ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** One play line of a Mac CMS title: {@code vod_play_from} name plus its episodes. */
    public static final class Line {
        public String label = "";
        public List<String[]> episodes = new ArrayList<>();
    }

    /** Splits a Mac CMS {@code vod_play_url} into its play lines. */
    public static List<Line> parseLines(String playUrl, String playFrom) {
        List<Line> out = new ArrayList<>();
        if (playUrl == null || playUrl.isEmpty()) {
            return out;
        }
        String[] urls = playUrl.split("\\$\\$\\$");
        String[] froms = (playFrom == null || playFrom.isEmpty()) ? new String[0] : playFrom.split("\\$\\$\\$");
        for (int i = 0; i < urls.length; i++) {
            Line line = new Line();
            line.label = i < froms.length && !froms[i].trim().isEmpty() ? froms[i].trim() : "线路" + (i + 1);
            for (String ep : urls[i].split("#")) {
                if (ep.isEmpty()) {
                    continue;
                }
                int j = ep.indexOf('$');
                String name = j > 0 ? ep.substring(0, j) : "播放";
                String url = j > 0 ? ep.substring(j + 1) : ep;
                if (!url.isEmpty()) {
                    line.episodes.add(new String[]{name, url});
                }
            }
            if (!line.episodes.isEmpty()) {
                out.add(line);
            }
        }
        return out;
    }

    public static boolean looksLikeMedia(String url) {
        if (url == null) {
            return false;
        }
        String u = url.toLowerCase();
        return u.contains(".m3u8") || u.contains(".mp4") || u.contains(".mkv") || u.contains(".flv")
                || u.contains(".ts") || u.contains(".mov");
    }

    /**
     * Some collectors hand out a "/share/xxxx" page instead of the playlist. Follow it and pull the
     * first playlist URL out of the HTML.
     */
    public static String resolveMediaUrl(String url, String referer) {
        if (url == null || url.isEmpty() || looksLikeMedia(url)) {
            return url;
        }
        try {
            Server.Resp r = Server.fetch(url, referer, "text/html,application/xhtml+xml,*/*");
            if (!r.ok()) {
                return null;
            }
            String html = r.body;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("https?://[^\"'<>\\\\\\s]+\\.m3u8[^\"'<>\\\\\\s]*").matcher(html);
            if (m.find()) {
                return m.group(0);
            }
            m = java.util.regex.Pattern
                    .compile("\"url\"\\s*:\\s*\"(https?://[^\"]+)\"").matcher(html);
            if (m.find()) {
                return m.group(1);
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}
