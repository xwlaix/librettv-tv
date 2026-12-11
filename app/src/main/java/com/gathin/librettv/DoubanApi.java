package com.gathin.librettv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Fetches trending recommendations from Douban's public search_subjects endpoint.
 *
 * <p>No Android framework classes are referenced here so parsing and fetching can be exercised on
 * a plain JVM.
 */
public final class DoubanApi {

    public static final String REFERER = "https://movie.douban.com/";
    private static final String JSON_ACCEPT = "application/json, text/plain, */*";
    private static final String BASE_URL = "https://movie.douban.com/j/search_subjects";

    public enum Tab {
        TV("热门剧集", "tv", "热门"),
        MOVIE("热门电影", "movie", "热门"),
        ANIME("热门动漫", "tv", "日本动画"),
        VARIETY("热门综艺", "tv", "综艺");

        public final String label;
        public final String type;
        public final String tag;

        Tab(String label, String type, String tag) {
            this.label = label;
            this.type = type;
            this.tag = tag;
        }
    }

    public static final class Item {
        public String id = "";
        public String title = "";
        public String rate = "";
        public String cover = "";
        public String episodesInfo = "";
        public boolean isNew;
    }

    private DoubanApi() {
    }

    /**
     * Loads a page of subjects for {@code tab}, preferring the instance's {@code /api/douban}
     * endpoint when proxying, then falling back to direct Douban access and {@link Server#fetch}.
     */
    public static List<Item> fetch(Tab tab, int pageStart, int pageLimit) {
        if (tab == null) {
            return new ArrayList<>();
        }
        int safeStart = Math.max(0, pageStart);
        int safeLimit = pageLimit > 0 ? pageLimit : 20;

        if (Server.viaProxy() && Server.loggedIn()) {
            try {
                String instancePath = "/api/douban"
                        + "?type=" + URLEncoder.encode(tab.type, "UTF-8")
                        + "&tag=" + URLEncoder.encode(tab.tag, "UTF-8")
                        + "&pageStart=" + safeStart
                        + "&pageSize=" + safeLimit;
                Server.Resp instResp = Server.get(instancePath);
                if (instResp.ok()) {
                    List<Item> instItems = parseSubjects(instResp.body);
                    if (!instItems.isEmpty()) {
                        return instItems;
                    }
                }
            } catch (Exception ignored) {
            }
        }

        String url;
        try {
            url = BASE_URL
                    + "?type=" + URLEncoder.encode(tab.type, "UTF-8")
                    + "&tag=" + URLEncoder.encode(tab.tag, "UTF-8")
                    + "&sort=recommend"
                    + "&page_limit=" + safeLimit
                    + "&page_start=" + safeStart;
        } catch (Exception e) {
            return new ArrayList<>();
        }

        Server.Resp directResp = Server.direct(url, REFERER, JSON_ACCEPT);
        List<Item> items = directResp.ok() ? parseSubjects(directResp.body) : new ArrayList<>();
        if ((!directResp.ok() || items.isEmpty()) && Server.viaProxy() && Server.loggedIn()) {
            Server.Resp proxyResp = Server.fetch(url, REFERER, JSON_ACCEPT);
            if (proxyResp.ok()) {
                List<Item> proxyItems = parseSubjects(proxyResp.body);
                if (!proxyItems.isEmpty()) {
                    return proxyItems;
                }
            }
        }
        return items;
    }

    /** Parses either raw Douban {@code subjects} or LibreTV {@code /api/douban} {@code items}. */
    public static List<Item> parseSubjects(String json) {
        List<Item> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        try {
            JSONObject obj = new JSONObject(json);
            JSONArray subjects = obj.optJSONArray("subjects");
            if (subjects == null) {
                subjects = obj.optJSONArray("items");
            }
            if (subjects == null) {
                return out;
            }
            for (int i = 0; i < subjects.length(); i++) {
                JSONObject it = subjects.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                Item item = new Item();
                item.id = optStr(it, "id");
                item.title = optStr(it, "title");
                item.rate = optStr(it, "rate");
                if (item.rate.isEmpty()) {
                    item.rate = optStr(it, "rating");
                }
                item.cover = optStr(it, "cover");
                item.episodesInfo = optStr(it, "episodes_info");
                if (item.episodesInfo.isEmpty()) {
                    item.episodesInfo = optStr(it, "episodesInfo");
                }
                item.isNew = it.optBoolean("is_new", it.optBoolean("isNew", false));
                if (!item.title.trim().isEmpty()) {
                    out.add(item);
                }
            }
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
        return out;
    }

    private static String optStr(JSONObject obj, String key) {
        return obj.isNull(key) ? "" : obj.optString(key, "");
    }
}
