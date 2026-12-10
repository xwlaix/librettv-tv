package com.gathin.librettv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Live TV playlist sources and M3U/TXT channel parsing.
 *
 * <p>Pure Java (no Android framework dependency) so list merging, playlist parsing, and
 * persistence encoding can be unit-tested on the JVM.
 */
public final class LiveSources {

    public static final class LiveSource {
        public final String key;
        public final String name;
        public final String url;
        public final String epg;
        public final boolean remote;

        public LiveSource(String key, String name, String url, String epg, boolean remote) {
            this.key = key == null ? "" : key;
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
            this.epg = epg == null ? "" : epg;
            this.remote = remote;
        }
    }

    public static final class Channel {
        public final String name;
        public final String url;
        public final String group;
        public final String logo;
        public final String sourceName;

        public Channel(String name, String url, String group, String logo, String sourceName) {
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
            this.group = group == null ? "" : group;
            this.logo = logo == null ? "" : logo;
            this.sourceName = sourceName == null ? "" : sourceName;
        }
    }

    /** Result of fetching and parsing one live source playlist, preserving any error message. */
    public static final class FetchResult {
        public final List<Channel> channels;
        public final String error;

        public FetchResult(List<Channel> channels, String error) {
            this.channels = channels == null ? Collections.emptyList() : channels;
            this.error = error;
        }

        public boolean ok() {
            return error == null;
        }
    }

    private static final String DEFAULT_GROUP = "未分组";
    private static final String DEFAULT_CHANNEL_NAME = "频道";
    private static final String DEFAULT_CUSTOM_NAME = "自定义直播";

    private static final Pattern GENRE_LINE = Pattern.compile("(?i)^(.*?)[,，]\\s*#genre#\\s*$");
    private static final Pattern ATTR_GROUP = attrPattern("group-title");
    private static final Pattern ATTR_LOGO = attrPattern("tvg-logo");
    private static final Pattern ATTR_NAME = attrPattern("tvg-name");

    /** Active live sources in display order (remote entries first, custom entries after). */
    public static volatile List<LiveSource> ALL = Collections.emptyList();

    private LiveSources() {
    }

    private static Pattern attrPattern(String attr) {
        return Pattern.compile("(?i)(?:^|[^a-z0-9_-])" + Pattern.quote(attr) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
    }

    /**
     * Atomically replaces {@link #ALL} by merging {@code remote} and {@code custom}, deduplicating
     * by URL case-insensitively with {@code remote} taking precedence.
     */
    public static synchronized void apply(List<LiveSource> remote, List<LiveSource> custom) {
        List<LiveSource> next = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        addUniqueSources(remote, next, seen);
        addUniqueSources(custom, next, seen);
        ALL = Collections.unmodifiableList(next);
    }

    private static void addUniqueSources(List<LiveSource> from, List<LiveSource> into, Set<String> seen) {
        if (from == null) {
            return;
        }
        for (LiveSource s : from) {
            if (s == null || s.url == null) {
                continue;
            }
            String norm = s.url.trim().toLowerCase(Locale.ROOT);
            if (norm.isEmpty() || !seen.add(norm)) {
                continue;
            }
            into.add(s);
        }
    }

    /**
     * Parses a JSON array of live sources, accepting both {@code {name, url, epg?}} objects and
     * plain URL strings. Only {@code http://} and {@code https://} URLs are kept.
     */
    public static List<LiveSource> parseList(JSONArray arr) {
        List<LiveSource> out = new ArrayList<>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            Object item = arr.opt(i);
            if (item instanceof JSONObject) {
                JSONObject o = (JSONObject) item;
                String url = optTrimmed(o, "url");
                if (!isHttpUrl(url)) {
                    continue;
                }
                String name = optTrimmed(o, "name");
                if (name.isEmpty()) {
                    name = hostOrFallback(url, url);
                }
                String epg = optTrimmed(o, "epg");
                boolean remote = o.optBoolean("remote", true);
                out.add(new LiveSource(keyOf(url), name, url, epg, remote));
            } else if (item instanceof String) {
                String url = ((String) item).trim();
                if (!isHttpUrl(url)) {
                    continue;
                }
                out.add(new LiveSource(keyOf(url), hostOrFallback(url, url), url, "", true));
            }
        }
        return out;
    }

    public static String encode(List<LiveSource> list) {
        JSONArray arr = new JSONArray();
        if (list == null) {
            return arr.toString();
        }
        for (LiveSource s : list) {
            if (s == null || !isHttpUrl(s.url)) {
                continue;
            }
            try {
                JSONObject o = new JSONObject();
                o.put("name", s.name);
                o.put("url", s.url);
                if (!s.epg.isEmpty()) {
                    o.put("epg", s.epg);
                }
                if (!s.remote) {
                    o.put("remote", false);
                }
                arr.put(o);
            } catch (Exception ignored) {
                // Skip entries that cannot be serialized.
            }
        }
        return arr.toString();
    }

    public static List<LiveSource> decode(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new ArrayList<>();
        }
        try {
            return parseList(new JSONArray(json));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /**
     * Parses user-configured live playlist URLs separated by commas or newlines. Entries may be
     * {@code name,http...} pairs (where {@code name} does not contain {@code ://}) or bare
     * {@code http://}/{@code https://} URLs.
     */
    public static List<LiveSource> parseCustomUrls(String raw) {
        List<LiveSource> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        Set<String> seen = new HashSet<>();
        for (String line : raw.split("\\r?\\n")) {
            String trimmedLine = line.trim();
            if (trimmedLine.isEmpty()) {
                continue;
            }
            String pendingName = null;
            for (String segment : trimmedLine.split("[,，]")) {
                String seg = segment.trim();
                if (seg.isEmpty()) {
                    continue;
                }
                if (isHttpUrl(seg)) {
                    String norm = seg.toLowerCase(Locale.ROOT);
                    if (seen.add(norm)) {
                        String name = (pendingName != null && !pendingName.isEmpty())
                                ? pendingName
                                : hostOrFallback(seg, DEFAULT_CUSTOM_NAME);
                        out.add(new LiveSource(keyOf(seg), name, seg, "", false));
                    }
                    pendingName = null;
                } else if (!seg.contains("://")) {
                    pendingName = seg;
                } else {
                    // Non-HTTP scheme breaks any preceding name pairing.
                    pendingName = null;
                }
            }
        }
        return out;
    }

    /**
     * Parses standard M3U ({@code #EXTM3U}/{@code #EXTINF}) and domestic TXT ({@code group,#genre#}
     * and {@code name,url}) playlists into deduplicated {@link Channel} entries.
     */
    public static List<Channel> parsePlaylist(String text, String sourceName) {
        List<Channel> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return out;
        }
        String srcName = sourceName == null ? "" : sourceName.trim();
        String body = text.startsWith("\uFEFF") ? text.substring(1) : text;

        Set<String> seenUrls = new HashSet<>();
        String currentTxtGroup = "";
        boolean hasPendingExtinf = false;
        String pendingName = "";
        String pendingGroup = "";
        String pendingLogo = "";

        for (String rawLine : body.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }

            if (startsWithIgnoreCase(line, "#EXTINF")) {
                int commaIdx = lastCommaOutsideQuotes(line);
                String header = commaIdx >= 0 ? line.substring(0, commaIdx) : line;
                String afterComma = commaIdx >= 0 ? line.substring(commaIdx + 1).trim() : "";

                pendingGroup = extractAttr(header, ATTR_GROUP);
                pendingLogo = extractAttr(header, ATTR_LOGO);
                String tvgName = extractAttr(header, ATTR_NAME);
                pendingName = !afterComma.isEmpty() ? afterComma : tvgName;
                hasPendingExtinf = true;
                continue;
            }

            if (startsWithIgnoreCase(line, "#EXTGRP:")) {
                String grp = line.substring(8).trim();
                if (hasPendingExtinf && pendingGroup.isEmpty() && !grp.isEmpty()) {
                    pendingGroup = grp;
                }
                continue;
            }

            if (line.startsWith("#")) {
                // Skip #EXTM3U, #EXTVLCOPT, and comments without dropping pending #EXTINF state.
                continue;
            }

            Matcher genreMatcher = GENRE_LINE.matcher(line);
            if (genreMatcher.matches()) {
                currentTxtGroup = genreMatcher.group(1).trim();
                hasPendingExtinf = false;
                pendingName = "";
                pendingGroup = "";
                pendingLogo = "";
                continue;
            }

            if (isHttpUrl(line)) {
                if (seenUrls.add(line)) {
                    String chName;
                    String chGroup;
                    String chLogo;
                    if (hasPendingExtinf) {
                        chName = pendingName.isEmpty() ? DEFAULT_CHANNEL_NAME : pendingName;
                        chGroup = !pendingGroup.isEmpty()
                                ? pendingGroup
                                : (currentTxtGroup.isEmpty() ? DEFAULT_GROUP : currentTxtGroup);
                        chLogo = pendingLogo;
                    } else {
                        chName = DEFAULT_CHANNEL_NAME;
                        chGroup = currentTxtGroup.isEmpty() ? DEFAULT_GROUP : currentTxtGroup;
                        chLogo = "";
                    }
                    out.add(new Channel(chName, line, chGroup, chLogo, srcName));
                }
                hasPendingExtinf = false;
                pendingName = "";
                pendingGroup = "";
                pendingLogo = "";
                continue;
            }

            // TXT channel format: "channelName,http://..."
            int splitIdx = findTxtChannelSplit(line);
            if (splitIdx >= 0) {
                String chName = line.substring(0, splitIdx).trim();
                String chUrl = line.substring(splitIdx + 1).trim();
                if (seenUrls.add(chUrl)) {
                    String safeName = chName.isEmpty() ? DEFAULT_CHANNEL_NAME : chName;
                    String safeGroup = currentTxtGroup.isEmpty() ? DEFAULT_GROUP : currentTxtGroup;
                    out.add(new Channel(safeName, chUrl, safeGroup, "", srcName));
                }
                hasPendingExtinf = false;
                pendingName = "";
                pendingGroup = "";
                pendingLogo = "";
                continue;
            }

            // Unrecognized non-comment line (e.g., rtsp:// or plain text) clears pending #EXTINF.
            hasPendingExtinf = false;
            pendingName = "";
            pendingGroup = "";
            pendingLogo = "";
        }
        return out;
    }

    /** Fetches and parses channels for {@code src}, returning an empty list on failure. */
    public static List<Channel> fetchChannels(LiveSource src) {
        return fetchChannelsResult(src).channels;
    }

    /** Fetches and parses channels for {@code src}, retaining any transport or HTTP error. */
    public static FetchResult fetchChannelsResult(LiveSource src) {
        if (src == null || src.url == null || src.url.trim().isEmpty()) {
            return new FetchResult(Collections.emptyList(), "直播源地址为空");
        }
        Server.Resp r = Server.fetch(src.url.trim(), null, "*/*");
        if (!r.ok()) {
            String err = (r.error != null && !r.error.isEmpty()) ? r.error : "HTTP " + r.code;
            return new FetchResult(Collections.emptyList(), err);
        }
        return new FetchResult(parsePlaylist(r.body, src.name), null);
    }

    private static boolean isHttpUrl(String s) {
        if (s == null) {
            return false;
        }
        String lower = s.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static String optTrimmed(JSONObject o, String key) {
        if (o == null || o.isNull(key)) {
            return "";
        }
        return o.optString(key, "").trim();
    }

    private static String hostOrFallback(String url, String fallback) {
        try {
            String host = new URL(url).getHost();
            return (host != null && !host.isEmpty()) ? host : fallback;
        } catch (MalformedURLException e) {
            return fallback;
        }
    }

    private static String keyOf(String url) {
        String norm = url == null ? "" : url.trim().toLowerCase(Locale.ROOT);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(norm.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("live_");
            for (int i = 0; i < 5; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "live_" + Integer.toHexString(norm.hashCode());
        }
    }

    private static boolean startsWithIgnoreCase(String s, String prefix) {
        return s.length() >= prefix.length() && s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static int lastCommaOutsideQuotes(String line) {
        char quote = 0;
        int lastComma = -1;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == ',') {
                lastComma = i;
            }
        }
        return lastComma;
    }

    private static String extractAttr(String header, Pattern pattern) {
        Matcher m = pattern.matcher(header);
        if (!m.find()) {
            return "";
        }
        String val = m.group(1) != null ? m.group(1) : m.group(2);
        return val == null ? "" : val.trim();
    }

    private static int findTxtChannelSplit(String line) {
        int comma = line.indexOf(',');
        if (comma >= 0 && isHttpUrl(line.substring(comma + 1).trim())) {
            return comma;
        }
        int cnComma = line.indexOf('，');
        if (cnComma >= 0 && isHttpUrl(line.substring(cnComma + 1).trim())) {
            return cnComma;
        }
        return -1;
    }
}
