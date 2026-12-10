package com.gathin.librettv;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared thread pools and main-thread dispatcher for the application.
 */
public final class AppExecutors {

    private static final ExecutorService NETWORK =
            Executors.newFixedThreadPool(6, daemonFactory("ltv-net-", true));
    private static final ExecutorService IMAGE =
            Executors.newFixedThreadPool(4, daemonFactory("ltv-img-", true));
    private static final ExecutorService DISK =
            Executors.newSingleThreadExecutor(daemonFactory("ltv-disk", false));
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private AppExecutors() {
    }

    private static ThreadFactory daemonFactory(final String namePrefix, final boolean numbered) {
        final AtomicInteger seq = new AtomicInteger(1);
        return r -> {
            String name = numbered ? namePrefix + seq.getAndIncrement() : namePrefix;
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    /** Shared pool for API and network I/O requests (6 threads). */
    public static ExecutorService network() {
        return NETWORK;
    }

    /** Shared pool for poster image loading and decoding (4 threads). */
    public static ExecutorService image() {
        return IMAGE;
    }

    /** Serialized single-thread executor for disk persistence tasks. */
    public static ExecutorService disk() {
        return DISK;
    }

    /** Returns the main UI thread {@link Handler}. */
    public static Handler main() {
        return MAIN;
    }

    /** Posts a runnable to execute on the main UI thread. */
    public static void postMain(Runnable r) {
        if (r != null) {
            MAIN.post(r);
        }
    }
}
