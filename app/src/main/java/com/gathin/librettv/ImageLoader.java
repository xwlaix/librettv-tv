package com.gathin.librettv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Small poster loader: memory + disk cache, in-flight deduplication, no third-party image library. */
public final class ImageLoader {

    private static final int MAX_MEMORY_CACHE_BYTES = Math.max(
            8 * 1024 * 1024,
            (int) Math.min(32L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8));
    private static final long DISK_CACHE_MAX_BYTES = 40L * 1024 * 1024;
    private static final long DISK_CACHE_TARGET_BYTES = 30L * 1024 * 1024;
    private static final int MAX_POSTER_WIDTH = 480;

    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(MAX_MEMORY_CACHE_BYTES) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value == null ? 0 : value.getByteCount();
                }
            };
    private static final Map<String, List<WeakReference<ImageView>>> IN_FLIGHT = new HashMap<>();
    private static final Object DISK_LOCK = new Object();

    private static volatile File cacheDir;

    private ImageLoader() {
    }

    /** Initializes the poster disk cache directory; safe to call multiple times. */
    public static synchronized void init(Context context) {
        if (context == null || (cacheDir != null && cacheDir.exists())) {
            return;
        }
        Context app = context.getApplicationContext();
        File baseDir = app != null ? app.getCacheDir() : context.getCacheDir();
        if (baseDir == null) {
            return;
        }
        File dir = new File(baseDir, "posters");
        if (dir.exists() || dir.mkdirs()) {
            cacheDir = dir;
        }
    }

    public static void load(ImageView view, String url, String referer) {
        if (view == null) {
            return;
        }
        if (cacheDir == null && view.getContext() != null) {
            init(view.getContext());
        }
        if (url == null || url.isEmpty()) {
            view.setTag(null);
            view.setImageDrawable(null);
            return;
        }
        if (url.equals(view.getTag()) && view.getDrawable() != null) {
            return;
        }
        view.setTag(url);
        Bitmap cached = CACHE.get(url);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        view.setImageDrawable(null);

        final boolean shouldSubmit;
        synchronized (IN_FLIGHT) {
            cached = CACHE.get(url);
            if (cached != null) {
                view.setImageBitmap(cached);
                return;
            }
            List<WeakReference<ImageView>> waiters = IN_FLIGHT.get(url);
            if (waiters != null) {
                waiters.add(new WeakReference<>(view));
                shouldSubmit = false;
            } else {
                waiters = new ArrayList<>();
                waiters.add(new WeakReference<>(view));
                IN_FLIGHT.put(url, waiters);
                shouldSubmit = true;
            }
        }
        if (!shouldSubmit) {
            return;
        }
        try {
            AppExecutors.image().execute(() -> {
                Bitmap bmp = null;
                try {
                    bmp = loadFromDiskOrNetwork(url, referer);
                    if (bmp != null) {
                        CACHE.put(url, bmp);
                    }
                } finally {
                    final List<WeakReference<ImageView>> waiters;
                    synchronized (IN_FLIGHT) {
                        waiters = IN_FLIGHT.remove(url);
                    }
                    if (bmp != null && waiters != null && !waiters.isEmpty()) {
                        final Bitmap result = bmp;
                        AppExecutors.postMain(() -> {
                            for (WeakReference<ImageView> ref : waiters) {
                                ImageView iv = ref.get();
                                if (iv != null && url.equals(iv.getTag())) {
                                    iv.setImageBitmap(result);
                                }
                            }
                        });
                    }
                }
            });
        } catch (RuntimeException e) {
            synchronized (IN_FLIGHT) {
                IN_FLIGHT.remove(url);
            }
        }
    }

    private static Bitmap loadFromDiskOrNetwork(String url, String referer) {
        String key = sha256Hex(url);
        Bitmap diskBmp = readDiskCache(key);
        if (diskBmp != null) {
            return diskBmp;
        }
        byte[] bytes = downloadBytes(url, referer);
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        Bitmap bmp = decodeBytes(bytes);
        if (bmp != null) {
            writeDiskCache(key, bytes);
        }
        return bmp;
    }

    private static byte[] downloadBytes(String url, String referer) {
        try {
            // Through the instance when the proxy switch is on: a poster CDN the TV cannot reach
            // itself is then fetched by the NAS like every other collector request.
            Server.Resp r = Server.fetch(url, referer, "image/*,*/*");
            if (r == null || !r.ok() || r.raw == null || r.raw.length == 0) {
                return null;
            }
            return r.raw;
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap decodeBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            while (opts.outWidth / sample > MAX_POSTER_WIDTH) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    private static Bitmap readDiskCache(String key) {
        File dir = cacheDir;
        if (dir == null) {
            return null;
        }
        File file = new File(dir, key);
        byte[] bytes;
        synchronized (DISK_LOCK) {
            if (!file.isFile()) {
                return null;
            }
            bytes = readFileBytes(file);
            if (bytes != null) {
                file.setLastModified(System.currentTimeMillis());
            }
        }
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        Bitmap bmp = decodeBytes(bytes);
        if (bmp == null) {
            synchronized (DISK_LOCK) {
                file.delete();
            }
        }
        return bmp;
    }

    private static void writeDiskCache(String key, byte[] bytes) {
        File dir = cacheDir;
        if (dir == null || bytes == null || bytes.length == 0) {
            return;
        }
        synchronized (DISK_LOCK) {
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            File target = new File(dir, key);
            File tmp = new File(dir, key + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.flush();
            } catch (IOException e) {
                tmp.delete();
                return;
            }
            if (target.exists() && !target.delete()) {
                tmp.delete();
                return;
            }
            if (!tmp.renameTo(target)) {
                tmp.delete();
                return;
            }
            trimDiskCacheLocked(dir);
        }
    }

    private static void trimDiskCacheLocked(File dir) {
        File[] entries = dir.listFiles();
        if (entries == null || entries.length == 0) {
            return;
        }
        List<File> files = new ArrayList<>(entries.length);
        long totalSize = 0L;
        for (File entry : entries) {
            if (entry.isFile()) {
                if (entry.getName().endsWith(".tmp")) {
                    entry.delete();
                    continue;
                }
                files.add(entry);
                totalSize += entry.length();
            }
        }
        if (totalSize <= DISK_CACHE_MAX_BYTES) {
            return;
        }
        Map<File, Long> mtimes = new HashMap<>(files.size());
        for (File f : files) {
            mtimes.put(f, f.lastModified());
        }
        files.sort((a, b) -> Long.compare(mtimes.get(a), mtimes.get(b)));
        for (File f : files) {
            if (totalSize < DISK_CACHE_TARGET_BYTES) {
                break;
            }
            long len = f.length();
            if (f.delete()) {
                totalSize -= len;
            }
        }
    }

    private static byte[] readFileBytes(File file) {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(file.length(), 256 * 1024))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
