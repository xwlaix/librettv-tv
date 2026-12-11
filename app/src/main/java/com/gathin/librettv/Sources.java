package com.gathin.librettv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The collectors the app talks to.
 *
 * <p>The built-in list is the one upstream shipped (KeyRotate/LibreTV-App, js/config.js). Once a
 * LibreTV instance answers, its list replaces the built-in one — that is what makes the TV follow
 * whatever the NAS was deployed with — and the built-in list stays as the fallback for when the
 * instance cannot be reached and nothing was cached yet.
 */
public final class Sources {

    public static final class Source {
        public final String key;
        public final String name;
        /**
         * The collector's API root: a bare origin for the built-in entries, and for entries that
         * came from an instance whatever that instance reported, which is usually the full
         * ".../api.php/provide/vod" endpoint.
         */
        public final String api;
        public final boolean adult;
        /** Optional detail page root, as the instance reports it. */
        public final String detail;
        /** True when the entry came from a LibreTV instance. */
        public final boolean remote;
        /** Normalized quality label (e.g. "4K", "1080P", "720P"), or empty when unspecified. */
        public final String qualityLabel;
        /** Numeric quality score used for sorting (higher is better, 0 when unspecified). */
        public final int qualityRank;
        /** Consecutive health failure count as reported by the instance. */
        public final int failStreak;
        /** Primary collector key or name when this entry is a mirror, else empty. */
        public final String mirrorOf;

        Source(String key, String name, String api, boolean adult, String detail, boolean remote) {
            this(key, name, api, adult, detail, remote, "", 0, 0, "");
        }

        Source(String key, String name, String api, boolean adult, String detail, boolean remote,
               String qualityLabel, int qualityRank, int failStreak, String mirrorOf) {
            this.key = key;
            this.name = name;
            this.api = api;
            this.adult = adult;
            this.detail = detail == null ? "" : detail;
            this.remote = remote;
            this.qualityLabel = qualityLabel == null ? "" : qualityLabel;
            this.qualityRank = qualityRank;
            this.failStreak = Math.max(0, failStreak);
            this.mirrorOf = mirrorOf == null ? "" : mirrorOf;
        }

        public boolean isUnhealthy() {
            return failStreak >= 3;
        }

        public boolean isMirror() {
            return !mirrorOf.isEmpty();
        }

        /** Returns the API root normalized for {@code /api/search} and {@code /api/detail}. */
        public String vodBase() {
            if (api.toLowerCase(java.util.Locale.ROOT).contains("/api.php/provide/vod")) {
                String base = api;
                int q = base.indexOf('?');
                if (q >= 0) {
                    StringBuilder kept = new StringBuilder();
                    for (String param : base.substring(q + 1).split("&")) {
                        if (param.isEmpty() || param.startsWith("ac=")) {
                            continue;
                        }
                        if (kept.length() > 0) {
                            kept.append('&');
                        }
                        kept.append(param);
                    }
                    base = base.substring(0, q) + (kept.length() > 0 ? "?" + kept : "");
                }
                while (base.endsWith("/")) {
                    base = base.substring(0, base.length() - 1);
                }
                return base;
            }
            String trimmed = api;
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            return trimmed + "/api.php/provide/vod";
        }

        /** Scheme and host of the collector, used as the Referer when playing its streams. */
        public String origin() {
            try {
                URL u = new URL(api);
                int port = u.getPort();
                return u.getProtocol() + "://" + u.getHost() + (port > 0 ? ":" + port : "");
            } catch (MalformedURLException e) {
                return api;
            }
        }

        /**
         * The Mac CMS URL for one query, whatever shape {@link #api} has: a bare origin gets the
         * usual path appended, a full endpoint only gets its query.
         */
        public String vodUrl(String query) {
            if (api.toLowerCase().contains("/api.php/provide/vod")) {
                String base = api;
                int q = base.indexOf('?');
                if (q >= 0) {
                    // Some shared lists ship the endpoint with "?ac=list" already on it. Keeping
                    // that would make the collector answer with its category list, because the
                    // first ac wins, so every ac parameter is dropped before ours is appended.
                    StringBuilder kept = new StringBuilder();
                    for (String param : base.substring(q + 1).split("&")) {
                        if (param.isEmpty() || param.startsWith("ac=")) {
                            continue;
                        }
                        if (kept.length() > 0) {
                            kept.append('&');
                        }
                        kept.append(param);
                    }
                    base = base.substring(0, q) + (kept.length() > 0 ? "?" + kept : "");
                }
                return base + (base.contains("?") ? "&" : "?") + query;
            }
            return api + "/api.php/provide/vod/?" + query;
        }
    }

    /** Every collector in use, in the order the list shows them. */
    public static volatile List<Source> ALL = Collections.emptyList();
    public static volatile List<Source> NORMAL = Collections.emptyList();
    public static volatile List<Source> ADULT = Collections.emptyList();

    private static final List<Source> BUILTIN = new ArrayList<>();
    private static boolean loaded;

    private Sources() {
    }

    private static void add(String key, String name, String api, boolean adult) {
        BUILTIN.add(new Source(key, name, api, adult, "", false));
    }

    private static void put(Source s, List<Source> all, List<Source> normal, List<Source> adult) {
        all.add(s);
        (s.adult ? adult : normal).add(s);
    }

    /** Publishes unmodifiable snapshots of the active collector lists. */
    private static void publish(List<Source> sourceList) {
        List<Source> all = new ArrayList<>(sourceList);
        boolean hasMeta = false;
        for (Source s : all) {
            if (s.failStreak > 0 || s.qualityRank > 0) {
                hasMeta = true;
                break;
            }
        }
        if (hasMeta) {
            java.util.Comparator<Source> order = (a, b) -> {
                int unhealthyCmp = Boolean.compare(a.isUnhealthy(), b.isUnhealthy());
                if (unhealthyCmp != 0) {
                    return unhealthyCmp;
                }
                return Integer.compare(b.qualityRank, a.qualityRank);
            };
            Collections.sort(all, order);
        }
        List<Source> normal = new ArrayList<>();
        List<Source> adult = new ArrayList<>();
        for (Source s : all) {
            (s.adult ? adult : normal).add(s);
        }
        ALL = Collections.unmodifiableList(all);
        NORMAL = Collections.unmodifiableList(normal);
        ADULT = Collections.unmodifiableList(adult);
    }

    static {
        add("dyttzy", "电影天堂资源", "http://caiji.dyttzyapi.com", false);
        add("ruyi", "如意资源", "https://cj.rycjapi.com", false);
        add("bfzy", "暴风资源", "https://bfzyapi.com", false);
        add("tyyszy", "天涯资源", "https://tyyszy.com", false);
        add("xiaomaomi", "小猫咪资源", "https://zy.xiaomaomi.cc", false);
        add("ffzy", "非凡影视", "http://ffzy5.tv", false);
        add("heimuer", "黑木耳", "https://json.heimuer.xyz", false);
        add("zy360", "360资源", "https://360zy.com", false);
        add("wolong", "卧龙资源", "https://wolongzyw.com", false);
        add("hwba", "华为吧资源", "https://cjhwba.com", false);
        add("jisu", "极速资源", "https://jszyapi.com", false);
        add("dbzy", "豆瓣资源", "https://dbzy.com", false);
        add("mozhua", "魔爪资源", "https://mozhuazy.com", false);
        add("mdzy", "魔都资源", "https://www.mdzyapi.com", false);
        add("zuid", "最大资源", "https://api.zuidapi.com", false);
        add("yinghua", "樱花资源", "https://m3u8.apiyhzy.com", false);
        add("baidu", "百度云资源", "https://api.apibdzy.com", false);
        add("wujin", "无尽资源", "https://api.wujinapi.me", false);
        add("wwzy", "旺旺短剧", "https://wwzy.tv", false);
        add("ikun", "iKun资源", "https://ikunzyapi.com", false);
        add("testSource", "空内容测试源", "https://www.example.com", false);
        // Upstream keeps these commented out; they are listed here but start switched off.
        add("ckzy", "CK资源", "https://www.ckzy1.com", true);
        add("jkun", "jkun资源", "https://jkunzyapi.com", true);
        add("bwzy", "百万资源", "https://api.bwzym3u8.com", true);
        add("souav", "souav资源", "https://api.souavzy.vip", true);
        add("r155", "155资源", "https://155api.com", true);
        add("lsb", "lsb资源", "https://apilsbzy1.com", true);
        add("huangcang", "黄色仓库", "https://hsckzy.vip", true);
        add("yutu", "玉兔资源", "https://yutuzy10.com", true);
        publish(BUILTIN);
    }

    /**
     * Swaps the list in use. An empty {@code remote} falls back to the built-in collectors;
     * otherwise the instance's list is authoritative, with the built-in one appended only when
     * {@code mergeBuiltin} is set.
     */
    public static synchronized void apply(List<Source> remote, boolean mergeBuiltin) {
        List<Source> next = new ArrayList<>();
        if (remote != null && !remote.isEmpty()) {
            next.addAll(remote);
            if (mergeBuiltin) {
                for (Source b : BUILTIN) {
                    boolean dup = false;
                    for (Source s : next) {
                        if (s.api.equalsIgnoreCase(b.api)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        next.add(b);
                    }
                }
            }
        } else {
            next.addAll(BUILTIN);
        }
        publish(next);
    }

    /** Loads the list cached by the last sync, once per process. */
    public static synchronized void ensureLoaded(Server.Store store) {
        if (loaded) {
            return;
        }
        loaded = true;
        apply(decode(store.get(Server.K_REMOTE, "")), Server.mergeBuiltin());
    }

    public static boolean isBuiltinOnly() {
        List<Source> snapshot = ALL;
        for (Source s : snapshot) {
            if (s.remote) {
                return false;
            }
        }
        return true;
    }

    public static int builtinSize() {
        return BUILTIN.size();
    }

    /**
     * The entries of a LibreTV source array: {@code [{key|id?, name, url, detail?, isAdult?,
     * quality?, health?, mirrorOf?}]}.
     */
    public static List<Source> parse(JSONArray arr) {
        List<Source> out = new ArrayList<>();
        if (arr == null) {
            return out;
        }
        java.util.Set<String> usedKeys = new java.util.HashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String url = o.optString("url").trim();
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                continue;
            }
            String rawName = o.optString("name").trim();
            String name = rawName.isEmpty() ? hostOf(url) : rawName;
            String explicitKey = optClean(o, "key");
            if (explicitKey.isEmpty()) {
                explicitKey = optClean(o, "id");
            }
            String stableKey = explicitKey;
            if (stableKey.isEmpty() && !rawName.isEmpty()) {
                String candidate = nameKeyOf(rawName);
                if (!usedKeys.contains(candidate)) {
                    stableKey = candidate;
                }
            }
            if (stableKey.isEmpty()) {
                stableKey = keyOf(url);
            }
            usedKeys.add(stableKey);

            QualityInfo q = parseQuality(o);
            int failStreak = parseFailStreak(o);
            String mirrorOf = optClean(o, "mirrorOf");
            if (mirrorOf.isEmpty()) {
                mirrorOf = optClean(o, "mirror_of");
            }
            out.add(new Source(stableKey, name, url, o.optBoolean("isAdult", false),
                    o.optString("detail").trim(), true, q.label, q.rank, failStreak, mirrorOf));
        }
        return out;
    }

    private static final class QualityInfo {
        final String label;
        final int rank;

        QualityInfo(String label, int rank) {
            this.label = label;
            this.rank = rank;
        }
    }

    private static String optClean(JSONObject o, String key) {
        if (o == null || o.isNull(key)) {
            return "";
        }
        return o.optString(key, "").trim();
    }

    private static QualityInfo parseQuality(JSONObject o) {
        String cachedLabel = optClean(o, "qualityLabel");
        int cachedRank = o.optInt("qualityRank", 0);
        if (!cachedLabel.isEmpty() || cachedRank > 0) {
            return new QualityInfo(cachedLabel, cachedRank);
        }
        Object raw = o.has("quality") && !o.isNull("quality") ? o.opt("quality") : null;
        if (raw == null) {
            return new QualityInfo("", 0);
        }
        if (raw instanceof Number) {
            int rank = (int) Math.round(((Number) raw).doubleValue());
            return new QualityInfo(rank > 0 ? String.valueOf(rank) : "", Math.max(0, rank));
        }
        if (raw instanceof JSONObject) {
            JSONObject qObj = (JSONObject) raw;
            String label = optClean(qObj, "label");
            if (label.isEmpty()) {
                label = optClean(qObj, "tier");
            }
            if (label.isEmpty()) {
                label = optClean(qObj, "resolution");
            }
            if (label.isEmpty()) {
                label = optClean(qObj, "landscape");
            }
            if (label.isEmpty()) {
                label = optClean(qObj, "name");
            }
            int score = qObj.has("score") ? qObj.optInt("score", 0) : qObj.optInt("rank", 0);
            QualityInfo normalized = labelFromResolution(label);
            if (score <= 0) {
                return normalized;
            }
            return new QualityInfo(normalized.label.isEmpty() ? label : normalized.label, score);
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return new QualityInfo("", 0);
        }
        return labelFromResolution(text);
    }

    private static final java.util.regex.Pattern RES_PATTERN =
            java.util.regex.Pattern.compile("(\\d{3,4})\\s*[xX×]\\s*(\\d{3,4})");

    private static QualityInfo labelFromResolution(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new QualityInfo("", 0);
        }
        java.util.regex.Matcher m = RES_PATTERN.matcher(raw);
        if (m.find()) {
            int h = 0;
            try {
                h = Integer.parseInt(m.group(2));
            } catch (NumberFormatException ignored) {
            }
            if (h >= 2160) {
                return new QualityInfo("4K", 400);
            }
            if (h >= 1080) {
                return new QualityInfo("1080P", 300);
            }
            if (h >= 720) {
                return new QualityInfo("720P", 200);
            }
            if (h > 0) {
                return new QualityInfo(h + "P", 100);
            }
        }
        return qualityFromString(raw);
    }

    private static QualityInfo qualityFromString(String raw) {
        String lower = raw.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("4k") || lower.contains("2160")) {
            return new QualityInfo("4K", 400);
        }
        if (lower.contains("1080") || "fhd".equals(lower) || lower.contains("蓝光")) {
            return new QualityInfo("1080P", 300);
        }
        if (lower.contains("720") || "hd".equals(lower) || lower.contains("超清") || lower.contains("高清")) {
            return new QualityInfo("720P", 200);
        }
        if ("sd".equals(lower) || lower.contains("标清") || "low".equals(lower)) {
            return new QualityInfo("标清", 100);
        }
        if ("s".equals(lower) || "high".equals(lower)) {
            return new QualityInfo(raw.toUpperCase(java.util.Locale.ROOT), 400);
        }
        if ("a".equals(lower)) {
            return new QualityInfo("A", 300);
        }
        if ("b".equals(lower) || "medium".equals(lower)) {
            return new QualityInfo("B", 200);
        }
        if ("c".equals(lower)) {
            return new QualityInfo("C", 100);
        }
        try {
            int numeric = (int) Math.round(Double.parseDouble(raw));
            return new QualityInfo(numeric > 0 ? String.valueOf(numeric) : raw, Math.max(0, numeric));
        } catch (NumberFormatException ignored) {
            return new QualityInfo(raw, 0);
        }
    }

    private static int parseFailStreak(JSONObject o) {
        JSONObject health = o.optJSONObject("health");
        if (health != null) {
            if (health.has("failStreak")) {
                return Math.max(0, health.optInt("failStreak", 0));
            }
            if (health.has("fail_streak")) {
                return Math.max(0, health.optInt("fail_streak", 0));
            }
        }
        if (o.has("failStreak")) {
            return Math.max(0, o.optInt("failStreak", 0));
        }
        if (o.has("fail_streak")) {
            return Math.max(0, o.optInt("fail_streak", 0));
        }
        return 0;
    }

    /**
     * Reads a subscription file on its own, for when the instance could not parse it for us:
     * a LibreTV source list, a bare array of sources or of catalogue entries, or the Apple CMS
     * sites of a TVBOX config. The rules mirror the instance's own parser.
     */
    public static List<Source> parseSubscription(String text) throws Exception {
        String body = text == null ? "" : text.trim();
        if (body.startsWith("\uFEFF")) {
            body = body.substring(1);
        }
        body = stripJsonArtifacts(body);
        if (body.startsWith("[")) {
            JSONArray arr = new JSONArray(body);
            JSONArray plain = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || (o.has("enabled") && !o.optBoolean("enabled", true))) {
                    continue;
                }
                JSONObject copy = new JSONObject(o.toString());
                if (o.has("baseUrl") && !o.has("url")) {
                    copy.put("url", o.optString("baseUrl"));
                }
                plain.put(copy);
            }
            return parse(plain);
        }
        JSONObject obj = new JSONObject(body);
        JSONArray sources = obj.optJSONArray("sources");
        if (sources != null) {
            return parse(sources);
        }
        JSONArray sites = obj.optJSONArray("sites");
        if (sites == null) {
            return new ArrayList<>();
        }
        JSONArray plain = new JSONArray();
        for (int i = 0; i < sites.length(); i++) {
            JSONObject site = sites.optJSONObject(i);
            if (site == null) {
                continue;
            }
            String api = site.optString("api").trim();
            if (api.isEmpty()) {
                continue;
            }
            // type 1 is a plain Apple CMS interface; 3 and csp_/jar/js/py need the TVBOX engine.
            int type = site.has("type") ? site.optInt("type", 1) : -1;
            if (type == 3 || SPIDER.matcher(api).find()) {
                continue;
            }
            if (!api.startsWith("http://") && !api.startsWith("https://")) {
                continue;
            }
            if ("0".equals(site.optString("searchable", "1").trim())) {
                continue;
            }
            boolean cms = type == 1 || (type == -1 || type == 0 || type == 4) && CMS_API.matcher(api).find();
            if (cms) {
                JSONObject entry = new JSONObject()
                        .put("name", site.optString("name"))
                        .put("url", api)
                        .put("isAdult", site.optBoolean("isAdult", false));
                String siteKey = optClean(site, "key");
                if (!siteKey.isEmpty()) {
                    entry.put("key", siteKey);
                }
                plain.put(entry);
            }
        }
        return parse(plain);
    }

    private static final java.util.regex.Pattern SPIDER =
            java.util.regex.Pattern.compile("(?i)^csp_|\\.(?:jar|js|py)(?:[?#].*)?$");
    private static final java.util.regex.Pattern CMS_API =
            java.util.regex.Pattern.compile("(?i)/api\\.php/provide/vod(?!/at/xml)(?:[/?#]|$)");

    /**
     * Shared TVBOX configs carry line comments, block comments, raw control characters inside
     * strings and trailing commas, all of which the TVBOX client tolerates and strict JSON does
     * not. Comments are only removed outside strings, so "https://" survives.
     */
    static String stripJsonArtifacts(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean inString = false;
        boolean lineComment = false;
        boolean blockComment = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            char next = i + 1 < text.length() ? text.charAt(i + 1) : '\0';
            if (lineComment) {
                if (ch == '\n' || ch == '\r') {
                    lineComment = false;
                    out.append(ch);
                }
                continue;
            }
            if (blockComment) {
                if (ch == '*' && next == '/') {
                    blockComment = false;
                    i++;
                }
                continue;
            }
            if (inString) {
                if (ch < 0x20) {
                    out.append(ch == '\n' ? "\\n" : ch == '\r' ? "\\r" : ch == '\t' ? "\\t"
                            : String.format("\\u%04x", (int) ch));
                    continue;
                }
                out.append(ch);
                if (ch == '\\' && i + 1 < text.length()) {
                    out.append(next);
                    i++;
                } else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
                out.append(ch);
            } else if (ch == '/' && next == '/') {
                lineComment = true;
                i++;
            } else if (ch == '/' && next == '*') {
                blockComment = true;
                i++;
            } else {
                out.append(ch);
            }
        }
        // Trailing commas, now that no comment can sit between the comma and the bracket.
        StringBuilder clean = new StringBuilder(out.length());
        String stripped = out.toString();
        inString = false;
        for (int i = 0; i < stripped.length(); i++) {
            char ch = stripped.charAt(i);
            if (inString) {
                clean.append(ch);
                if (ch == '\\' && i + 1 < stripped.length()) {
                    clean.append(stripped.charAt(i + 1));
                    i++;
                } else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
                clean.append(ch);
                continue;
            }
            if (ch == ',') {
                int j = i + 1;
                while (j < stripped.length() && Character.isWhitespace(stripped.charAt(j))) {
                    j++;
                }
                if (j < stripped.length() && (stripped.charAt(j) == '}' || stripped.charAt(j) == ']')) {
                    continue;
                }
            }
            clean.append(ch);
        }
        return clean.toString();
    }

    public static String encode(List<Source> list) {
        JSONArray arr = new JSONArray();
        for (Source s : list) {
            JSONObject o = new JSONObject();
            try {
                if (s.key != null && !s.key.isEmpty()) {
                    o.put("key", s.key);
                }
                o.put("name", s.name);
                o.put("url", s.api);
                if (!s.detail.isEmpty()) {
                    o.put("detail", s.detail);
                }
                if (s.adult) {
                    o.put("isAdult", true);
                }
                if (!s.qualityLabel.isEmpty()) {
                    o.put("qualityLabel", s.qualityLabel);
                }
                if (s.qualityRank > 0) {
                    o.put("qualityRank", s.qualityRank);
                }
                if (s.failStreak > 0) {
                    o.put("failStreak", s.failStreak);
                }
                if (!s.mirrorOf.isEmpty()) {
                    o.put("mirrorOf", s.mirrorOf);
                }
                arr.put(o);
            } catch (Exception ignored) {
                // An entry that cannot be described is simply not cached.
            }
        }
        return arr.toString();
    }

    public static List<Source> decode(String json) {
        if (json == null || json.isEmpty()) {
            return new ArrayList<>();
        }
        try {
            return parse(new JSONArray(json));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /** Derives the fallback URL hash key for migrating pre-stable-key preferences. */
    public static String urlKeyOf(String url) {
        return url == null ? "" : keyOf(url);
    }

    /** Stable key derived from collector display name so domain/mirror swaps keep user toggles. */
    private static String nameKeyOf(String name) {
        return hashKey("n_", name.trim().toLowerCase(java.util.Locale.ROOT));
    }

    /** A key that stays the same across syncs, so switches and caches follow the collector. */
    private static String keyOf(String url) {
        return hashKey("r_", url.trim().toLowerCase(java.util.Locale.ROOT));
    }

    private static String hashKey(String prefix, String norm) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(norm.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(prefix);
            for (int i = 0; i < 5; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return prefix + Integer.toHexString(norm.hashCode());
        }
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (MalformedURLException e) {
            return url;
        }
    }

    public static Source byKey(String key) {
        if (key == null) {
            return null;
        }
        List<Source> snapshot = ALL;
        for (Source s : snapshot) {
            if (s.key.equals(key)) {
                return s;
            }
        }
        for (Source s : BUILTIN) {
            if (s.key.equals(key)) {
                return s;
            }
        }
        return null;
    }
}
