package home.ovladac.tv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Obaly z mzstatic.com: stažení na pozadí, paměťová cache, velikost přes URL (…/512x512bb.jpg). */
final class Images {
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(40 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());

    /** Apple dává obaly v libovolné velikosti – stačí přepsat rozměr v adrese. */
    static String sized(String url, int px) {
        if (url == null) return null;
        return url.replaceFirst("/\\d+x\\d+(bb|cc|bf)?\\.(jpg|png|webp)$", "/" + px + "x" + px + "bb.jpg");
    }

    Bitmap cached(String url) { return url == null ? null : cache.get(url); }

    /** Výsledek přijde na hlavním vlákně (null = nepovedlo se). */
    void load(String url, Consumer<Bitmap> done) {
        if (url == null) { done.accept(null); return; }
        Bitmap b = cache.get(url);
        if (b != null) { done.accept(b); return; }
        pool.execute(() -> {
            Bitmap bm = fetch(url);
            if (bm != null) cache.put(url, bm);
            main.post(() -> done.accept(bm));
        });
    }

    private static Bitmap fetch(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(8000);
            try (InputStream in = c.getInputStream()) { return BitmapFactory.decodeStream(in); }
        } catch (Exception e) {
            Log.w(NavService.TAG, "obal " + url + ": " + e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    void shutdown() { pool.shutdownNow(); }
}
