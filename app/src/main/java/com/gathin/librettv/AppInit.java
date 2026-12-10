package com.gathin.librettv;

import android.content.Context;

/**
 * Idempotent process-wide bootstrap for server defaults, cached sources, and poster disk cache.
 */
public final class AppInit {

    private static boolean initialized;

    private AppInit() {
    }

    /** Ensures core application state is initialized once per process. */
    public static synchronized void ensure(Context context) {
        if (initialized || context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        if (app == null) {
            app = context;
        }
        Server.Store store = Prefs.store(app);
        Server.setDefaults(
                BuildConfig.DEFAULT_URL,
                BuildConfig.DEFAULT_ALT,
                BuildConfig.DEFAULT_PASSWORD,
                BuildConfig.DEFAULT_SOURCES_URLS);
        Server.init(store);
        Sources.ensureLoaded(store);
        Prefs.loadLiveSources(app);
        ImageLoader.init(app);
        initialized = true;
    }
}
