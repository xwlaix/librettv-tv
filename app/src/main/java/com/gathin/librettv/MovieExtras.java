package com.gathin.librettv;

import android.content.Context;
import android.content.Intent;

import java.util.List;

/**
 * Centralizes building and parsing {@link Intent} extras for movie details and playback.
 */
public final class MovieExtras {

    private MovieExtras() {
    }

    /** Builds an {@link Intent} targeting {@link DetailActivity} populated from {@code m}. */
    public static Intent detailIntent(Context context, Api.Movie m) {
        Intent intent = new Intent(context, DetailActivity.class);
        if (m == null) {
            return intent;
        }
        intent.putExtra("id", safe(m.id));
        intent.putExtra("name", safe(m.name));
        intent.putExtra("pic", safe(m.pic));
        intent.putExtra("content", safe(m.content));
        intent.putExtra("year", safe(m.year));
        intent.putExtra("area", safe(m.area));
        intent.putExtra("type", safe(m.type));
        intent.putExtra("remarks", safe(m.remarks));
        intent.putExtra("playUrl", safe(m.playUrl));
        intent.putExtra("playFrom", safe(m.playFrom));
        intent.putExtra("sourceKey", safe(m.sourceKey));
        intent.putExtra("sourceName", safe(m.sourceName));
        intent.putExtra("sourceUrl", safe(m.sourceUrl));
        intent.putExtra("director", safe(m.director));
        intent.putExtra("actor", safe(m.actor));
        if (m.mirrors != null && m.mirrors.size() > 1) {
            intent.putExtra("mirrorsJson", Api.encodeMirrors(m.mirrors));
        }
        return intent;
    }

    /** Decodes mirror candidates carried by a detail {@link Intent}. */
    public static List<Api.Movie> mirrorsFromIntent(Intent intent) {
        if (intent == null) {
            return Api.decodeMirrors(null);
        }
        return Api.decodeMirrors(intent.getStringExtra("mirrorsJson"));
    }

    /** Builds an {@link Intent} targeting {@link PlayerActivity} for a live TV channel list. */
    public static Intent playLiveIntent(Context context, List<LiveSources.Channel> channels, int index) {
        Intent intent = new Intent(context, PlayerActivity.class);
        if (channels == null || channels.isEmpty()) {
            return intent;
        }
        int safeIndex = Math.max(0, Math.min(index, channels.size() - 1));
        LiveSources.Channel current = channels.get(safeIndex);
        String[] names = new String[channels.size()];
        String[] urls = new String[channels.size()];
        for (int i = 0; i < channels.size(); i++) {
            LiveSources.Channel ch = channels.get(i);
            names[i] = ch != null ? safe(ch.name) : "";
            urls[i] = ch != null ? safe(ch.url) : "";
        }
        intent.putExtra("isLive", true);
        intent.putExtra("url", current != null ? safe(current.url) : "");
        intent.putExtra("title", current != null ? safe(current.name) : "");
        intent.putExtra("episodeName", current != null ? safe(current.group) : "");
        intent.putExtra("channelNames", names);
        intent.putExtra("channelUrls", urls);
        intent.putExtra("channelIndex", safeIndex);
        return intent;
    }

    /** Reconstructs an {@link Api.Movie} from {@link Intent} extras, defaulting missing fields to empty strings. */
    public static Api.Movie movieFromIntent(Intent intent) {
        Api.Movie m = new Api.Movie();
        if (intent == null) {
            return m;
        }
        m.id = extra(intent, "id");
        m.name = extra(intent, "name");
        m.pic = extra(intent, "pic");
        m.content = extra(intent, "content");
        m.year = extra(intent, "year");
        m.area = extra(intent, "area");
        m.type = extra(intent, "type");
        m.remarks = extra(intent, "remarks");
        m.playUrl = extra(intent, "playUrl");
        m.playFrom = extra(intent, "playFrom");
        m.sourceKey = extra(intent, "sourceKey");
        m.sourceName = extra(intent, "sourceName");
        m.sourceUrl = extra(intent, "sourceUrl");
        m.director = extra(intent, "director");
        m.actor = extra(intent, "actor");
        return m;
    }

    /**
     * Builds an {@link Intent} targeting {@link PlayerActivity} from a history entry and its source,
     * and attaches the matching episode line extras for auto-advance.
     */
    public static Intent playIntentFromHistory(Context context, History.Entry e, Sources.Source s) {
        Intent intent = new Intent(context, PlayerActivity.class);
        if (e == null) {
            return intent;
        }
        String episodeUrl = safe(e.episodeUrl);
        String episodeName = safe(e.episodeName);
        String referer = safe(e.referer);
        if (referer.isEmpty() && s != null) {
            referer = s.origin() + "/";
        }
        String playUrl = safe(e.playUrl);
        String playFrom = safe(e.playFrom);

        intent.putExtra("url", episodeUrl);
        intent.putExtra("referer", referer);
        intent.putExtra("resumePosition", e.finished ? 0L : e.positionMs);
        intent.putExtra("durationMs", e.durationMs);
        intent.putExtra("title", safe(e.name));
        intent.putExtra("episodeName", episodeName);
        intent.putExtra("pic", safe(e.pic));
        intent.putExtra("year", safe(e.year));
        intent.putExtra("type", safe(e.type));
        intent.putExtra("remarks", safe(e.remarks));
        intent.putExtra("playUrl", playUrl);
        intent.putExtra("playFrom", playFrom);
        intent.putExtra("sourceKey", safe(e.sourceKey));
        intent.putExtra("sourceName", safe(e.sourceName));
        intent.putExtra("vodId", safe(e.id));
        intent.putExtra("historyKey", safe(e.key));

        attachEpisodeLine(intent, Api.parseLines(playUrl, playFrom), episodeUrl, episodeName);
        return intent;
    }

    /**
     * Finds the line containing the target episode—matching {@code episodeUrl} first and falling
     * back to {@code episodeName}—and writes {@code episodeNames}, {@code episodeUrls}, and
     * {@code episodeIndex} onto {@code intent}.
     */
    public static void attachEpisodeLine(Intent intent, List<Api.Line> lines, String episodeUrl, String episodeName) {
        if (intent == null || lines == null || lines.isEmpty()) {
            return;
        }
        String targetUrl = safe(episodeUrl);
        String targetName = safe(episodeName);

        Api.Line matchedLine = null;
        int matchedIndex = -1;

        for (Api.Line line : lines) {
            if (line == null || line.episodes == null || line.episodes.isEmpty()) {
                continue;
            }
            List<String[]> episodes = line.episodes;
            for (int i = 0; i < episodes.size(); i++) {
                String[] ep = episodes.get(i);
                if (ep == null || ep.length < 2) {
                    continue;
                }
                if (!targetUrl.isEmpty() && targetUrl.equals(ep[1])) {
                    matchedLine = line;
                    matchedIndex = i;
                    break;
                }
                if (matchedLine == null && !targetName.isEmpty() && targetName.equals(ep[0])) {
                    matchedLine = line;
                    matchedIndex = i;
                }
            }
            if (matchedLine == line && matchedIndex >= 0
                    && !targetUrl.isEmpty()
                    && targetUrl.equals(episodes.get(matchedIndex)[1])) {
                break;
            }
        }

        if (matchedLine != null && matchedIndex >= 0) {
            List<String[]> episodes = matchedLine.episodes;
            String[] names = new String[episodes.size()];
            String[] urls = new String[episodes.size()];
            for (int i = 0; i < episodes.size(); i++) {
                String[] ep = episodes.get(i);
                names[i] = ep != null && ep.length > 0 ? safe(ep[0]) : "";
                urls[i] = ep != null && ep.length > 1 ? safe(ep[1]) : "";
            }
            intent.putExtra("episodeNames", names);
            intent.putExtra("episodeUrls", urls);
            intent.putExtra("episodeIndex", matchedIndex);
        }
    }

    private static String extra(Intent intent, String key) {
        return safe(intent.getStringExtra(key));
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
