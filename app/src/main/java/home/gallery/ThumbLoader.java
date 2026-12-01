package home.gallery;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.ThumbnailUtils;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.File;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Async thumbnails from the system thumbnail cache, with a memory LRU on top. */
final class ThumbLoader {
    static final int[] SIZES = {512, 384, 256};

    private static final LruCache<String, Bitmap> cache =
            new LruCache<String, Bitmap>((int) Math.min(Runtime.getRuntime().maxMemory() / 5, 120L << 20)) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getAllocationByteCount();
                }
            };

    // LIFO: when flinging, the cells that just came on screen are loaded first.
    private static final ThreadPoolExecutor exec = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new LinkedBlockingDeque<Runnable>() {
                @Override
                public boolean offer(Runnable r) {
                    return offerFirst(r);
                }
            });

    private static final Handler main = new Handler(Looper.getMainLooper());

    static {
        exec.allowCoreThreadTimeOut(true);
    }

    private ThumbLoader() {
    }

    private static String key(MediaItem m, int size) {
        return m.id + ":" + m.modified + ":" + m.uri.hashCode() + ":" + size;
    }

    /** Largest cached thumbnail for the item, if any. */
    static Bitmap peek(MediaItem m) {
        for (int s : SIZES) {
            Bitmap b = cache.get(key(m, s));
            if (b != null) return b;
        }
        return null;
    }

    static void load(ImageView view, MediaItem m, int size) {
        String key = key(m, size);
        view.setTag(R.id.thumb_key, key);
        Bitmap cached = cache.get(key);
        if (cached != null) {
            view.animate().cancel();
            view.setAlpha(1f);
            view.setImageBitmap(cached);
            return;
        }
        view.setImageDrawable(null);
        Context app = view.getContext().getApplicationContext();
        exec.execute(() -> {
            // The cell may have been recycled for another item while we waited in the queue.
            if (!key.equals(view.getTag(R.id.thumb_key))) return;
            Bitmap b = fetch(app, m, size);
            if (b == null) return;
            cache.put(key, b);
            main.post(() -> {
                if (!key.equals(view.getTag(R.id.thumb_key))) return;
                view.setImageBitmap(b);
                view.setAlpha(0f);
                view.animate().alpha(1f).setDuration(120).start();
            });
        });
    }

    /** Blocking. Trashed items can't be opened through MediaStore, so fall back to the file. */
    static Bitmap fetch(Context c, MediaItem m, int size) {
        Size s = new Size(size, size);
        try {
            return c.getContentResolver().loadThumbnail(m.uri, s, null);
        } catch (Exception ignored) {
            // fall through
        }
        if (m.path != null) {
            try {
                File f = new File(m.path);
                return m.video ? ThumbnailUtils.createVideoThumbnail(f, s, null)
                        : ThumbnailUtils.createImageThumbnail(f, s, null);
            } catch (Exception ignored) {
                // unreadable
            }
        }
        return null;
    }
}
