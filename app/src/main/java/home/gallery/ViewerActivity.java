package home.gallery;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Insets;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Full-screen swipeable viewer. Also handles "open image with…" from other apps. */
public class ViewerActivity extends Activity {
    private static final String TAG = "Viewer";
    private static final int RC_PHOTO_EDIT = 301;

    // The list can be thousands of items: too big for an Intent, so it is handed over in memory.
    private static List<MediaItem> pendingItems;
    private static int pendingIndex;
    private static boolean pendingTrash;
    static long lastViewedId = -1;

    static void open(Activity from, List<MediaItem> items, int index, boolean trash) {
        pendingItems = new ArrayList<>(items);
        pendingIndex = index;
        pendingTrash = trash;
        from.startActivity(new Intent(from, ViewerActivity.class));
    }

    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private List<MediaItem> items = new ArrayList<>();
    private boolean trashMode;
    private ViewPager2 pager;
    private PageAdapter adapter;
    private View topBar, bottomBar;
    private TextView title, subtitle;
    private LinearLayout actions;
    private boolean chromeVisible = true;
    private int maxDecode;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent in = getIntent();
        int index = 0;
        if (Intent.ACTION_VIEW.equals(in.getAction()) && in.getData() != null) {
            items.add(MediaRepo.single(this, in.getData(), in.getType()));
        } else if (pendingItems != null) {
            items = pendingItems;
            index = Math.max(0, Math.min(pendingIndex, items.size() - 1));
            trashMode = pendingTrash;
            pendingItems = null;
        }
        if (items.isEmpty()) {
            finish();
            return;
        }

        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.activity_viewer);
        pager = findViewById(R.id.pager);
        topBar = findViewById(R.id.viewer_top);
        bottomBar = findViewById(R.id.viewer_bottom);
        title = findViewById(R.id.viewer_title);
        subtitle = findViewById(R.id.viewer_subtitle);
        actions = (LinearLayout) bottomBar;

        DisplayMetrics dm = getResources().getDisplayMetrics();
        maxDecode = Math.min(4096, Math.max(dm.widthPixels, dm.heightPixels) * 2);

        int topPad = topBar.getPaddingTop(), bottomPad = bottomBar.getPaddingBottom();
        findViewById(R.id.viewer_root).setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            topBar.setPadding(bars.left + Ui.dp(this, 4), topPad + bars.top, bars.right + Ui.dp(this, 4), topBar.getPaddingBottom());
            bottomBar.setPadding(bars.left, bottomBar.getPaddingTop(), bars.right, bottomPad + bars.bottom);
            return WindowInsets.CONSUMED;
        });

        findViewById(R.id.viewer_back).setOnClickListener(v -> finish());
        findViewById(R.id.viewer_info).setOnClickListener(v -> {
            MediaItem m = current();
            if (m != null) MediaActions.showInfo(this, m);
        });

        adapter = new PageAdapter();
        pager.setAdapter(adapter);
        pager.setOffscreenPageLimit(1);
        pager.setCurrentItem(index, false);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                updateChrome();
            }
        });
        updateChrome();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    private MediaItem current() {
        int p = pager.getCurrentItem();
        return p >= 0 && p < items.size() ? items.get(p) : null;
    }

    private void updateChrome() {
        MediaItem m = current();
        if (m == null) return;
        lastViewedId = m.id;
        title.setText(m.date > 0 ? Ui.fullDate(m.date) : m.name);
        StringBuilder sub = new StringBuilder();
        if (items.size() > 1) sub.append(pager.getCurrentItem() + 1).append(" из ").append(Ui.count(items.size()));
        else sub.append(m.name);
        if (trashMode && m.expires > 0) {
            long days = Math.max(0, (m.expires * 1000 - System.currentTimeMillis()) / 86_400_000L);
            sub.append("  ·  удалится через ").append(days).append(" дн.");
        }
        subtitle.setText(sub);
        buildActions(m);
    }

    private void buildActions(MediaItem m) {
        actions.removeAllViews();
        List<MediaItem> one = Collections.singletonList(m);
        if (trashMode) {
            addAction(R.drawable.ic_restore, "Восстановить", v -> MediaActions.restore(this, one));
            addAction(R.drawable.ic_delete_forever, "Удалить навсегда", v -> MediaActions.deleteForever(this, one));
            return;
        }
        addAction(R.drawable.ic_share, "Поделиться", v -> MediaActions.share(this, one));
        if (m.inStore()) {
            addAction(m.favorite ? R.drawable.ic_favorite : R.drawable.ic_favorite_border,
                    m.favorite ? "В избранном" : "Избранное", v -> MediaActions.favorite(this, one, !m.favorite));
        }
        if (!m.video) addAction(R.drawable.ic_edit, "Изменить", v -> startActivityForResult(
                new Intent(this, PhotoEditActivity.class).setDataAndType(m.uri, m.mime), RC_PHOTO_EDIT));
        if (m.inStore()) addAction(R.drawable.ic_delete, "Удалить", v -> MediaActions.trash(this, one));
        addAction(R.drawable.ic_more, "Ещё", v -> showMore(v, m));
    }

    private void addAction(int icon, String label, View.OnClickListener click) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        b.setBackgroundResource(tv.resourceId);
        b.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        b.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24)));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(0xDDFFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setSingleLine(true);
        t.setPadding(0, Ui.dp(this, 4), 0, 0);
        t.setGravity(Gravity.CENTER);
        b.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        b.setOnClickListener(click);
        actions.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    }

    private void showMore(View anchor, MediaItem m) {
        PopupMenu pm = new PopupMenu(this, anchor);
        Menu menu = pm.getMenu();
        menu.add(0, 1, 0, "Сведения");
        if (!m.video) menu.add(0, 2, 1, "Установить как…");
        if (!m.video) menu.add(0, 6, 2, "Изменить в другом приложении");
        menu.add(0, 3, 2, "Открыть в другом приложении");
        if (m.inStore()) {
            menu.add(0, 4, 3, "Переименовать");
            menu.add(0, 5, 4, "Переместить в альбом");
        }
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: MediaActions.showInfo(this, m); break;
                case 2: MediaActions.setAs(this, m); break;
                case 3: MediaActions.openWith(this, m); break;
                case 4: MediaActions.rename(this, m); break;
                case 5: MediaActions.move(this, Collections.singletonList(m)); break;
                case 6: MediaActions.edit(this, m); break;
            }
            return true;
        });
        pm.show();
    }

    @Override
    protected void onActivityResult(int rc, int result, Intent data) {
        super.onActivityResult(rc, result, data);
        if (rc == RC_PHOTO_EDIT) {
            // The original may have been replaced: decode it again.
            if (result == RESULT_OK) adapter.notifyItemChanged(pager.getCurrentItem());
            return;
        }
        List<MediaItem> done = MediaActions.onResult(this, rc, result, this::updateChrome);
        if (done == null) return;
        if (rc == MediaActions.RC_TRASH || rc == MediaActions.RC_DELETE || rc == MediaActions.RC_RESTORE) {
            for (MediaItem m : done) {
                int i = items.indexOf(m);
                if (i < 0) continue;
                items.remove(i);
                adapter.notifyItemRemoved(i);
            }
            if (items.isEmpty()) {
                finish();
                return;
            }
        }
        updateChrome();
    }

    private void toggleChrome() {
        chromeVisible = !chromeVisible;
        for (View v : new View[]{topBar, bottomBar}) {
            v.animate().cancel();
            if (chromeVisible) {
                v.setVisibility(View.VISIBLE);
                v.animate().alpha(1f).setDuration(150).start();
            } else {
                v.animate().alpha(0f).setDuration(150).withEndAction(() -> v.setVisibility(View.GONE)).start();
            }
        }
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        if (chromeVisible) {
            c.show(WindowInsets.Type.systemBars());
        } else {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.systemBars());
        }
    }

    private void play(MediaItem m) {
        Intent i = new Intent(this, VideoActivity.class).setData(m.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (trashMode && m.path != null) i.putExtra(VideoActivity.EXTRA_PATH, m.path);
        startActivity(i);
    }

    // --- pages ---

    private void load(PageHolder h, MediaItem m) {
        io.execute(() -> {
            if (h.item != m) return;
            Drawable d = null;
            try {
                d = m.video ? videoFrame(m) : decode(m);
            } catch (Throwable t) {
                Log.w(TAG, "decode failed: " + m.uri, t);
            }
            Drawable result = d;
            main.post(() -> {
                if (h.item != m || isDestroyed()) return;
                if (result == null) {
                    if (h.zoom.getDrawable() == null) h.error.setVisibility(View.VISIBLE);
                    return;
                }
                h.zoom.setImageDrawable(result);
                if (result instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) result).start();
            });
        });
    }

    private Drawable decode(MediaItem m) throws IOException {
        try {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(getContentResolver(), m.uri), this::configure);
        } catch (IOException e) {
            if (m.path == null) throw e;
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(new File(m.path)), this::configure);
        }
    }

    private void configure(ImageDecoder decoder, ImageDecoder.ImageInfo info, ImageDecoder.Source src) {
        int w = info.getSize().getWidth(), h = info.getSize().getHeight();
        int longest = Math.max(w, h);
        if (longest > maxDecode) {
            float k = maxDecode / (float) longest;
            decoder.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
        }
    }

    private Drawable videoFrame(MediaItem m) {
        Bitmap b = ThumbLoader.fetch(this, m, 1280);
        return b == null ? null : new BitmapDrawable(getResources(), b);
    }

    private final class PageAdapter extends RecyclerView.Adapter<PageHolder> {
        @Override
        public int getItemCount() {
            return items.size();
        }

        @NonNull
        @Override
        public PageHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            FrameLayout root = new FrameLayout(ViewerActivity.this);
            root.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            ZoomImageView zoom = new ZoomImageView(ViewerActivity.this);
            root.addView(zoom, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            ImageView play = new ImageView(ViewerActivity.this);
            play.setImageResource(R.drawable.ic_play_circle);
            play.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            play.setElevation(6);
            play.setContentDescription("Воспроизвести");
            int s = Ui.dp(ViewerActivity.this, 80);
            root.addView(play, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
            TextView error = new TextView(ViewerActivity.this);
            error.setText("Не удалось открыть файл");
            error.setTextColor(0xB3FFFFFF);
            error.setVisibility(View.GONE);
            root.addView(error, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            return new PageHolder(root, zoom, play, error);
        }

        @Override
        public void onBindViewHolder(@NonNull PageHolder h, int pos) {
            MediaItem m = items.get(pos);
            h.item = m;
            h.error.setVisibility(View.GONE);
            h.zoom.setZoomEnabled(!m.video);
            h.zoom.setOnTap(ViewerActivity.this::toggleChrome);
            Bitmap thumb = ThumbLoader.peek(m);
            h.zoom.setImageDrawable(thumb != null ? new BitmapDrawable(getResources(), thumb) : null);
            h.play.setVisibility(m.video ? View.VISIBLE : View.GONE);
            h.play.setOnClickListener(v -> play(m));
            load(h, m);
        }

        @Override
        public void onViewRecycled(@NonNull PageHolder h) {
            Drawable d = h.zoom.getDrawable();
            if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).stop();
            h.item = null;
            h.zoom.setImageDrawable(null);
        }
    }

    private static final class PageHolder extends RecyclerView.ViewHolder {
        final ZoomImageView zoom;
        final ImageView play;
        final TextView error;
        MediaItem item;

        PageHolder(View v, ZoomImageView zoom, ImageView play, TextView error) {
            super(v);
            this.zoom = zoom;
            this.play = play;
            this.error = error;
        }
    }
}
