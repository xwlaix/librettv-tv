package com.gathin.librettv;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Which collectors are switched on, and everything else that has to outlive the process. */
public final class Prefs {

    private static final String FILE = "librettv";
    private static final String KEY_ENABLED = "enabled_sources";
    private static final String KEY_KNOWN = "known_sources";
    private static final String KEY_TREE = "category_tree_";
    private static final String KEY_LIVE_FAVORITES = "live_favorites";

    private Prefs() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** The instance settings and the session, as {@link Server} sees them. */
    public static Server.Store store(final Context c) {
        return new Server.Store() {
            @Override
            public String get(String key, String def) {
                String raw = prefs(c).getString(key, def);
                if (isSecretKey(key)) {
                    return SecretStore.decrypt(raw, def);
                }
                return raw;
            }

            @Override
            public void put(String key, String value) {
                String stored = isSecretKey(key) ? SecretStore.encrypt(value) : value;
                prefs(c).edit().putString(key, stored).apply();
            }
        };
    }

    private static boolean isSecretKey(String key) {
        return Server.K_PASSWORD.equals(key) || Server.K_COOKIE.equals(key);
    }

    /** Keeps the collector list of the last sync, so the app starts with it even when offline. */
    public static void saveRemote(Context c, List<Sources.Source> list) {
        store(c).put(Server.K_REMOTE, Sources.encode(list));
    }

    /** Keeps the synced live-source list so it survives offline restarts. */
    public static void saveRemoteLive(Context c, List<LiveSources.LiveSource> list) {
        if (c == null) {
            return;
        }
        store(c).put(Server.K_LIVE_REMOTE, LiveSources.encode(list));
    }

    /** Loads cached remote and custom live sources and applies them to {@link LiveSources#ALL}. */
    public static void loadLiveSources(Context c) {
        if (c == null) {
            return;
        }
        List<LiveSources.LiveSource> remote = LiveSources.decode(store(c).get(Server.K_LIVE_REMOTE, ""));
        List<LiveSources.LiveSource> custom = LiveSources.parseCustomUrls(Server.customLiveUrlsRaw());
        LiveSources.apply(remote, custom);
    }

    private static Set<String> defaults() {
        Set<String> set = new HashSet<>();
        for (Sources.Source s : Sources.NORMAL) {
            set.add(s.key);
        }
        return set;
    }

    /**
     * Gives every collector the app has not seen before its default state: on, unless it is an
     * adult one. Without this a list that arrives from the instance would find a switch set that
     * only knows the built-in collectors, and everything new would show up switched off.
     */
    public static void sync(Context c) {
        SharedPreferences p = prefs(c);
        Set<String> known = new HashSet<>(p.getStringSet(KEY_KNOWN, new HashSet<>()));
        Set<String> stored = p.getStringSet(KEY_ENABLED, null);
        Set<String> enabled = new HashSet<>(stored == null ? defaults() : stored);
        boolean changed = stored == null;
        for (Sources.Source s : Sources.ALL) {
            if (known.add(s.key)) {
                changed = true;
                String legacyKey = Sources.urlKeyOf(s.api);
                if (!legacyKey.equals(s.key) && known.contains(legacyKey)) {
                    if (enabled.contains(legacyKey)) {
                        enabled.add(s.key);
                    }
                } else if (!s.adult) {
                    enabled.add(s.key);
                }
            }
        }
        if (changed) {
            p.edit().putStringSet(KEY_KNOWN, known).putStringSet(KEY_ENABLED, enabled).apply();
        }
    }

    public static boolean isEnabled(Context c, Sources.Source s) {
        Set<String> stored = prefs(c).getStringSet(KEY_ENABLED, null);
        if (stored == null) {
            return !s.adult;
        }
        return stored.contains(s.key);
    }

    public static void setEnabled(Context c, Sources.Source s, boolean on) {
        Set<String> stored = prefs(c).getStringSet(KEY_ENABLED, null);
        Set<String> set = new HashSet<>(stored == null ? defaults() : stored);
        if (on) {
            set.add(s.key);
        } else {
            set.remove(s.key);
        }
        prefs(c).edit().putStringSet(KEY_ENABLED, set).apply();
    }

    public static void setAll(Context c, boolean on) {
        Set<String> set = new HashSet<>();
        if (on) {
            for (Sources.Source s : Sources.ALL) {
                set.add(s.key);
            }
        }
        prefs(c).edit().putStringSet(KEY_ENABLED, set).apply();
    }

    /** The category tree of a collector, once its groups have been worked out. */
    public static String categoryTree(Context c, String sourceKey) {
        return prefs(c).getString(KEY_TREE + sourceKey, null);
    }

    public static void saveCategoryTree(Context c, String sourceKey, String json) {
        prefs(c).edit().putString(KEY_TREE + sourceKey, json).apply();
    }

    public static Set<String> liveFavorites(Context c) {
        if (c == null) {
            return new HashSet<>();
        }
        Set<String> stored = prefs(c).getStringSet(KEY_LIVE_FAVORITES, null);
        return stored == null ? new HashSet<>() : new HashSet<>(stored);
    }

    public static boolean isLiveFavorite(Context c, String url) {
        if (c == null || url == null) {
            return false;
        }
        String trimmed = url.trim();
        return !trimmed.isEmpty() && liveFavorites(c).contains(trimmed);
    }

    /** Toggles favorite state for {@code url} and returns the new state. */
    public static synchronized boolean toggleLiveFavorite(Context c, String url) {
        if (c == null || url == null) {
            return false;
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        Set<String> set = liveFavorites(c);
        boolean nowFavorite;
        if (set.contains(trimmed)) {
            set.remove(trimmed);
            nowFavorite = false;
        } else {
            set.add(trimmed);
            nowFavorite = true;
        }
        prefs(c).edit().putStringSet(KEY_LIVE_FAVORITES, set).apply();
        return nowFavorite;
    }

    public static synchronized void setLiveFavorite(Context c, String url, boolean favorite) {
        if (c == null || url == null) {
            return;
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        Set<String> set = liveFavorites(c);
        boolean changed = favorite ? set.add(trimmed) : set.remove(trimmed);
        if (changed) {
            prefs(c).edit().putStringSet(KEY_LIVE_FAVORITES, set).apply();
        }
    }
}
