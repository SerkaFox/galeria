package home.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ImageDecoder;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.MediaStore;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Photo editor: crop (free or fixed aspect), rotate, flip, brightness / contrast / saturation /
 * warmth and filters. Edits are recorded as parameters on a small preview and replayed on the
 * full-resolution image when saving.
 */
public class PhotoEditActivity extends Activity {
    private static final String TAG = "PhotoEdit";
    private static final int RC_WRITE = 201;
    private static final int PREVIEW_MAX = 1600;

    private static final String[] FILTER_NAMES = {"Нет", "Ч/Б", "Сепия", "Яркий", "Тёплый", "Холодный", "Винтаж"};
    private static final String[] ADJUST_NAMES = {"Яркость", "Контраст", "Насыщенность", "Теплота"};

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private Uri source;
    private MediaItem item;
    private Bitmap original;   // decoded preview, unrotated
    private Bitmap rotated;    // preview after rotation / flip
    private Bitmap thumb;      // tiny version for filter previews

    // The edit, as parameters.
    private int rotation;      // 0, 90, 180, 270 clockwise
    private boolean flipped;
    private RectF crop = new RectF(0, 0, 1, 1);
    private final int[] adjust = new int[4]; // -100..100
    private int filter;

    private int tab;           // 0 crop, 1 adjust, 2 filters
    private int adjustIndex;

    private ImageView image;
    private CropOverlay overlay;
    private DrawOverlay draw;
    private LinearLayout panel, tabs;
    private SeekBar slider;
    private TextView sliderLabel;
    private ProgressBar progress;
    private View saveButton;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        source = getIntent().getData();
        if (source == null) {
            finish();
            return;
        }
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(buildUi());
        io.execute(() -> {
            try {
                item = MediaRepo.single(this, source, getIntent().getType());
                original = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), source), (d, info, s) -> {
                    d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight(), m = Math.max(w, h);
                    if (m > PREVIEW_MAX) d.setTargetSize(Math.round(w * (float) PREVIEW_MAX / m), Math.round(h * (float) PREVIEW_MAX / m));
                });
                float k = 160f / Math.max(original.getWidth(), original.getHeight());
                thumb = Bitmap.createScaledBitmap(original, Math.max(1, Math.round(original.getWidth() * k)),
                        Math.max(1, Math.round(original.getHeight() * k)), true);
                main.post(() -> {
                    if (isDestroyed()) return;
                    progress.setVisibility(View.GONE);
                    rebuildRotated();
                    showTab(0);
                });
            } catch (Exception | OutOfMemoryError e) {
                Log.w(TAG, "open failed", e);
                main.post(() -> {
                    Ui.toast(this, "Не удалось открыть фото");
                    finish();
                });
            }
        });
    }

    // --- UI ---

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(iconButton(R.drawable.ic_close, "Закрыть", v -> onBackPressed()));
        TextView title = new TextView(this);
        title.setText("Редактор");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setPadding(Ui.dp(this, 8), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(iconButton(R.drawable.ic_undo, "Сбросить всё", v -> resetAll()));
        TextView save = new TextView(this);
        save.setText("Сохранить");
        save.setTextColor(0xFF7AA7FF);
        save.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        save.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        save.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        save.setOnClickListener(this::askSave);
        saveButton = save;
        top.addView(save);
        // Height follows content: the status-bar inset is added as top padding.
        top.setMinimumHeight(Ui.dp(this, 56));
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout stage = new FrameLayout(this);
        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int m = Ui.dp(this, 20);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        ilp.setMargins(m, m, m, m);
        stage.addView(image, ilp);
        overlay = new CropOverlay(this);
        stage.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        draw = new DrawOverlay(this);
        draw.color = prefs().getInt("draw_color", draw.color);
        draw.width = prefs().getFloat("draw_width", draw.width);
        draw.tool = prefs().getInt("draw_tool", draw.tool);
        draw.setListener(() -> {
            if (tab == 3) rebuildDrawPanel();
        });
        stage.addView(draw, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        image.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncOverlay());
        progress = new ProgressBar(this);
        stage.addView(progress, new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48), Gravity.CENTER));
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setMinimumHeight(Ui.dp(this, 132));
        panel.setGravity(Gravity.CENTER);
        root.addView(panel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tabs = new LinearLayout(this);
        tabs.setGravity(Gravity.CENTER);
        String[] names = {"Обрезка", "Настройки", "Фильтры", "Рисование"};
        for (int i = 0; i < names.length; i++) {
            int index = i;
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setGravity(Gravity.CENTER);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            t.setOnClickListener(v -> showTab(index));
            tabs.addView(t, new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1));
        }
        root.addView(tabs);

        int topPad = top.getPaddingTop();
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top.setPadding(bars.left + Ui.dp(this, 4), topPad + bars.top, bars.right + Ui.dp(this, 4), 0);
            tabs.setPadding(bars.left, 0, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        return root;
    }

    private ImageButton iconButton(int icon, String label, View.OnClickListener click) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(icon);
        b.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        b.setBackgroundResource(tv.resourceId);
        b.setContentDescription(label);
        b.setTooltipText(label);
        b.setOnClickListener(click);
        int s = Ui.dp(this, 48);
        b.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return b;
    }

    private TextView chip(String text, boolean selected, View.OnClickListener click) {
        TextView c = new TextView(this);
        c.setText(text);
        c.setTextColor(selected ? Color.BLACK : Color.WHITE);
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        c.setGravity(Gravity.CENTER);
        int h = Ui.dp(this, 14), v = Ui.dp(this, 8);
        c.setPadding(h, v, h, v);
        c.setBackgroundResource(R.drawable.nav_pill);
        c.setSelected(true);
        c.setBackgroundTintList(ColorStateList.valueOf(selected ? 0xFF7AA7FF : 0x33FFFFFF));
        c.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        c.setLayoutParams(lp);
        return c;
    }

    private void showTab(int t) {
        if (rotated == null) return;
        if (tab == 0 && t != 0) crop = overlay.getCrop();
        tab = t;
        for (int i = 0; i < tabs.getChildCount(); i++) {
            TextView v = (TextView) tabs.getChildAt(i);
            v.setTextColor(i == t ? 0xFF7AA7FF : 0xB3FFFFFF);
        }
        panel.removeAllViews();
        if (t == 0) buildCropPanel();
        else if (t == 1) buildAdjustPanel();
        else if (t == 2) buildFilterPanel();
        else buildDrawPanel();
        updatePreview();
    }

    private void buildCropPanel() {
        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER);
        tools.addView(iconButton(R.drawable.ic_rotate, "Повернуть влево", v -> rotate(270)));
        tools.addView(iconButton(R.drawable.ic_rotate, "Повернуть вправо", v -> rotate(90)));
        ((ImageButton) tools.getChildAt(0)).setScaleX(-1f);
        tools.addView(iconButton(R.drawable.ic_flip, "Отразить слева направо", v -> flip()));
        tools.addView(iconButton(R.drawable.ic_flip_v, "Отразить сверху вниз", v -> flipVertical()));
        panel.addView(tools);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        String[] names = {"Свободно", "Оригинал", "1:1", "4:3", "3:4", "16:9", "9:16"};
        float[] values = {0, -1, 1, 4f / 3, 3f / 4, 16f / 9, 9f / 16};
        for (int i = 0; i < names.length; i++) {
            float a = values[i];
            row.addView(chip(names[i], false, v -> {
                overlay.setAspect(a);
                for (int j = 0; j < row.getChildCount(); j++) {
                    View c = row.getChildAt(j);
                    c.setBackgroundTintList(ColorStateList.valueOf(c == v ? 0xFF7AA7FF : 0x33FFFFFF));
                    ((TextView) c).setTextColor(c == v ? Color.BLACK : Color.WHITE);
                }
            }));
        }
        scroll.addView(row);
        panel.addView(scroll);
    }

    private void buildAdjustPanel() {
        sliderLabel = new TextView(this);
        sliderLabel.setTextColor(Color.WHITE);
        sliderLabel.setGravity(Gravity.CENTER);
        panel.addView(sliderLabel);
        slider = new SeekBar(this);
        slider.setMax(200);
        slider.setProgressTintList(ColorStateList.valueOf(0xFF7AA7FF));
        slider.setThumbTintList(ColorStateList.valueOf(0xFF7AA7FF));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(Ui.dp(this, 24), Ui.dp(this, 4), Ui.dp(this, 24), Ui.dp(this, 4));
        panel.addView(slider, slp);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (!user) return;
                adjust[adjustIndex] = p - 100;
                updateSliderLabel();
                updatePreview();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 8));
        for (int i = 0; i < ADJUST_NAMES.length; i++) {
            int index = i;
            row.addView(chip(ADJUST_NAMES[i], i == adjustIndex, v -> {
                adjustIndex = index;
                panel.removeAllViews();
                buildAdjustPanel();
            }));
        }
        scroll.addView(row);
        panel.addView(scroll);
        slider.setProgress(adjust[adjustIndex] + 100);
        updateSliderLabel();
    }

    private void updateSliderLabel() {
        int v = adjust[adjustIndex];
        sliderLabel.setText(ADJUST_NAMES[adjustIndex] + "  " + (v > 0 ? "+" : "") + v);
    }

    private void buildFilterPanel() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        Bitmap t = transformedThumb();
        for (int i = 0; i < FILTER_NAMES.length; i++) {
            int index = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(t);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setColorFilter(new ColorMatrixColorFilter(filterMatrix(i)));
            int s = Ui.dp(this, 68);
            if (i == filter) {
                iv.setBackgroundColor(0xFF7AA7FF);
                int b = Ui.dp(this, 3);
                iv.setPadding(b, b, b, b);
            }
            cell.addView(iv, new LinearLayout.LayoutParams(s, s));
            TextView label = new TextView(this);
            label.setText(FILTER_NAMES[i]);
            label.setTextColor(i == filter ? 0xFF7AA7FF : Color.WHITE);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            label.setPadding(0, Ui.dp(this, 4), 0, 0);
            cell.addView(label);
            cell.setOnClickListener(v -> {
                filter = index;
                panel.removeAllViews();
                buildFilterPanel();
                updatePreview();
            });
            row.addView(cell);
        }
        scroll.addView(row);
        panel.addView(scroll);
    }

    private static final String[] TOOL_NAMES = {"Авто", "Карандаш", "Стрелка", "Кружок", "Рамка"};
    private static final int[] INK = {0xFFFF3B30, 0xFFFFCC00, 0xFF0A84FF, 0xFF34C759, 0xFFFFFFFF, 0xFF111111};
    private static final float[] WIDTHS = {0.006f, 0.011f, 0.018f};

    private void buildDrawPanel() {
        LinearLayout first = new LinearLayout(this);
        first.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton undo = iconButton(R.drawable.ic_undo, "Убрать последнее", v -> draw.undo());
        undo.setAlpha(draw.shapes.isEmpty() ? 0.35f : 1f);
        first.addView(undo);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tools = new LinearLayout(this);
        tools.setPadding(0, Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        for (int i = 0; i < TOOL_NAMES.length; i++) {
            int t = i;
            tools.addView(chip(TOOL_NAMES[i], draw.tool == i, v -> {
                draw.tool = t;
                prefs().edit().putInt("draw_tool", t).apply();
                rebuildDrawPanel();
            }));
        }
        scroll.addView(tools);
        first.addView(scroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        panel.addView(first);

        LinearLayout second = new LinearLayout(this);
        second.setGravity(Gravity.CENTER_VERTICAL);
        HorizontalScrollView colorScroll = new HorizontalScrollView(this);
        colorScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout colors = new LinearLayout(this);
        colors.setGravity(Gravity.CENTER_VERTICAL);
        colors.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        // Your own recent colours first — they're the quick-access ones; the base set follows.
        java.util.List<Integer> recent = recentColors();
        for (int c : recent) colors.addView(colorDot(c));
        if (!recent.isEmpty()) {
            View sep = new View(this);
            sep.setBackgroundColor(0x44FFFFFF);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(Ui.dp(this, 1), Ui.dp(this, 22));
            sl.setMargins(Ui.dp(this, 5), 0, Ui.dp(this, 5), 0);
            colors.addView(sep, sl);
        }
        for (int c : INK) colors.addView(colorDot(c));
        // Any colour: a rainbow ring that opens the picker.
        android.graphics.drawable.GradientDrawable rainbow = new android.graphics.drawable.GradientDrawable();
        rainbow.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        rainbow.setGradientType(android.graphics.drawable.GradientDrawable.SWEEP_GRADIENT);
        rainbow.setColors(new int[]{0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000});
        ImageView palette = new ImageView(this);
        palette.setBackground(rainbow);
        palette.setImageResource(R.drawable.ic_add);
        palette.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        int pp = Ui.dp(this, 4);
        palette.setPadding(pp, pp, pp, pp);
        palette.setContentDescription("Любой цвет");
        palette.setTooltipText("Любой цвет");
        palette.setOnClickListener(v -> pickColor());
        int ps = Ui.dp(this, 28);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ps, ps);
        plp.setMargins(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        colorScroll.addView(colors);
        second.addView(colorScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Outside the scrolling row so it never slides off screen.
        second.addView(palette, plp);
        for (int i = 0; i < WIDTHS.length; i++) {
            float w = WIDTHS[i];
            View line = new View(this);
            line.setBackgroundColor(w == draw.width ? 0xFF7AA7FF : 0x99FFFFFF);
            int lh = Ui.dp(this, 2 + i * 2);
            FrameLayout hit = new FrameLayout(this);
            hit.setContentDescription("Толщина " + (i + 1));
            hit.setOnClickListener(v -> {
                draw.width = w;
                prefs().edit().putFloat("draw_width", w).apply();
                rebuildDrawPanel();
            });
            hit.addView(line, new FrameLayout.LayoutParams(Ui.dp(this, 22), lh, Gravity.CENTER));
            second.addView(hit, new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 40)));
        }
        View end = new View(this);
        second.addView(end, new LinearLayout.LayoutParams(Ui.dp(this, 8), 1));
        panel.addView(second);
    }

    private void rebuildDrawPanel() {
        panel.removeAllViews();
        buildDrawPanel();
    }

    private View colorDot(int c) {
        View dot = new View(this);
        dot.setBackgroundResource(R.drawable.check_bg);
        dot.setBackgroundTintList(ColorStateList.valueOf(c));
        boolean sel = c == draw.color;
        dot.setScaleX(sel ? 1.25f : 0.85f);
        dot.setScaleY(sel ? 1.25f : 0.85f);
        if (sel) dot.setElevation(Ui.dp(this, 3));
        dot.setOnClickListener(v -> setInk(c));
        int s = Ui.dp(this, 26);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s);
        lp.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        dot.setLayoutParams(lp);
        return dot;
    }

    private void setInk(int c) {
        draw.color = c;
        prefs().edit().putInt("draw_color", c).apply();
        rebuildDrawPanel();
    }

    private android.content.SharedPreferences prefs() {
        return getSharedPreferences("editor", MODE_PRIVATE);
    }

    /** Custom colours picked earlier, newest first (the six base colours aren't repeated). */
    private java.util.List<Integer> recentColors() {
        java.util.List<Integer> out = new ArrayList<>();
        for (String part : prefs().getString("draw_recent", "").split(",")) {
            if (part.isEmpty()) continue;
            try {
                out.add((int) Long.parseLong(part, 16));
            } catch (NumberFormatException ignored) {
                // skip junk
            }
        }
        return out;
    }

    private void rememberColor(int c) {
        for (int base : INK) if (base == c) return;
        java.util.List<Integer> list = recentColors();
        list.remove(Integer.valueOf(c));
        list.add(0, c);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size() && i < 4; i++) {
            if (sb.length() > 0) sb.append(',');
            sb.append(Integer.toHexString(list.get(i)));
        }
        prefs().edit().putString("draw_recent", sb.toString()).apply();
    }

    private void pickColor() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        box.setPadding(p, Ui.dp(this, 8), p, 0);
        ColorPickerView picker = new ColorPickerView(this);
        picker.setColor(draw.color);
        box.addView(picker);
        LinearLayout info = new LinearLayout(this);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(0, Ui.dp(this, 12), 0, 0);
        View swatch = new View(this);
        swatch.setBackgroundResource(R.drawable.check_bg);
        swatch.setBackgroundTintList(ColorStateList.valueOf(draw.color));
        info.addView(swatch, new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        android.widget.EditText hex = new android.widget.EditText(this);
        hex.setSingleLine(true);
        hex.setText(hexOf(draw.color));
        hex.setTypeface(android.graphics.Typeface.MONOSPACE);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        hl.setMargins(Ui.dp(this, 14), 0, 0, 0);
        info.addView(hex, hl);
        box.addView(info);
        boolean[] typing = {false};
        picker.setListener(c -> {
            swatch.setBackgroundTintList(ColorStateList.valueOf(c));
            if (!typing[0]) hex.setText(hexOf(c));
        });
        hex.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence t, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence t, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                String v = e.toString().trim().replace("#", "");
                if (!v.matches("[0-9a-fA-F]{6}")) return;
                int c = 0xFF000000 | Integer.parseInt(v, 16);
                typing[0] = true;
                picker.setColor(c);
                swatch.setBackgroundTintList(ColorStateList.valueOf(c));
                typing[0] = false;
            }
        });
        new AlertDialog.Builder(this)
                .setTitle("Цвет")
                .setView(box)
                .setPositiveButton("Выбрать", (d, w) -> {
                    int c = picker.getColor() | 0xFF000000;
                    rememberColor(c);
                    setInk(c);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private static String hexOf(int c) {
        return String.format(Locale.US, "#%06X", c & 0xFFFFFF);
    }

    // --- edit state ---

    private void rotate(int deg) {
        crop = overlay.getCrop();
        RectF c = crop;
        crop = deg == 90 ? new RectF(1 - c.bottom, c.left, 1 - c.top, c.right)
                : new RectF(c.top, 1 - c.right, c.bottom, 1 - c.left);
        // With the mirror applied last, turning the visible picture clockwise means rotating the
        // source the other way.
        rotation = (rotation + (flipped ? 360 - deg : deg)) % 360;
        rebuildRotated();
        overlay.reset();
        overlay.setCrop(crop);
        updatePreview();
    }

    private void flip() {
        crop = overlay.getCrop();
        crop = new RectF(1 - crop.right, crop.top, 1 - crop.left, crop.bottom);
        flipped = !flipped;
        rebuildRotated();
        overlay.setCrop(crop);
        updatePreview();
    }

    /** A vertical mirror is a horizontal one plus a half turn, so it needs no state of its own. */
    private void flipVertical() {
        crop = overlay.getCrop();
        crop = new RectF(crop.left, 1 - crop.bottom, crop.right, 1 - crop.top);
        flipped = !flipped;
        rotation = (rotation + 180) % 360;
        rebuildRotated();
        overlay.setCrop(crop);
        updatePreview();
    }

    private void resetAll() {
        rotation = 0;
        flipped = false;
        crop = new RectF(0, 0, 1, 1);
        java.util.Arrays.fill(adjust, 0);
        filter = 0;
        draw.shapes.clear();
        draw.invalidate();
        rebuildRotated();
        overlay.reset();
        showTab(tab);
    }

    private boolean isEdited() {
        if (rotation != 0 || flipped || filter != 0 || !draw.shapes.isEmpty()) return true;
        RectF c = tab == 0 ? overlay.getCrop() : crop;
        if (c.left > 0.001f || c.top > 0.001f || c.right < 0.999f || c.bottom < 0.999f) return true;
        for (int a : adjust) if (a != 0) return true;
        return false;
    }

    private Matrix geometry(int w, int h) {
        // Rotate first, then mirror: "flip" always means left-right as the user sees the photo.
        Matrix m = new Matrix();
        m.postRotate(rotation, w / 2f, h / 2f);
        if (flipped) m.postScale(-1, 1, w / 2f, h / 2f);
        return m;
    }

    private void rebuildRotated() {
        if (original == null) return;
        rotated = rotation == 0 && !flipped ? original
                : Bitmap.createBitmap(original, 0, 0, original.getWidth(), original.getHeight(), geometry(original.getWidth(), original.getHeight()), true);
    }

    private Bitmap transformedThumb() {
        return rotation == 0 && !flipped ? thumb
                : Bitmap.createBitmap(thumb, 0, 0, thumb.getWidth(), thumb.getHeight(), geometry(thumb.getWidth(), thumb.getHeight()), true);
    }

    private void updatePreview() {
        if (rotated == null) return;
        if (tab == 0) {
            image.setImageBitmap(rotated);
            image.setColorFilter(null);
            overlay.setVisibility(View.VISIBLE);
            overlay.setCrop(crop);
            draw.setVisibility(View.GONE);
        } else {
            overlay.setVisibility(View.GONE);
            draw.setVisibility(View.VISIBLE);
            draw.setEnabled(tab == 3);
            image.setImageBitmap(cropBitmap(rotated, crop));
            image.setColorFilter(new ColorMatrixColorFilter(colorMatrix()));
        }
        image.post(this::syncOverlay);
    }

    private void syncOverlay() {
        Drawable d = image.getDrawable();
        if (d == null) return;
        RectF r = new RectF(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        image.getImageMatrix().mapRect(r);
        r.offset(image.getLeft(), image.getTop());
        if (tab == 0) overlay.setImage(r, d.getIntrinsicWidth() / (float) d.getIntrinsicHeight());
        else draw.setImage(r);
    }

    private static Bitmap cropBitmap(Bitmap b, RectF c) {
        int x = Math.round(c.left * b.getWidth()), y = Math.round(c.top * b.getHeight());
        int w = Math.max(1, Math.min(b.getWidth() - x, Math.round(c.width() * b.getWidth())));
        int h = Math.max(1, Math.min(b.getHeight() - y, Math.round(c.height() * b.getHeight())));
        if (x == 0 && y == 0 && w == b.getWidth() && h == b.getHeight()) return b;
        return Bitmap.createBitmap(b, x, y, w, h);
    }

    // --- colour ---

    private ColorMatrix colorMatrix() {
        ColorMatrix m = filterMatrix(filter);
        float bright = adjust[0] * 1.2f;
        float contrast = 1f + adjust[1] / 100f;
        float t = 128f * (1 - contrast) + bright;
        ColorMatrix bc = new ColorMatrix(new float[]{
                contrast, 0, 0, 0, t,
                0, contrast, 0, 0, t,
                0, 0, contrast, 0, t,
                0, 0, 0, 1, 0});
        ColorMatrix sat = new ColorMatrix();
        sat.setSaturation(1f + adjust[2] / 100f);
        float w = adjust[3] / 100f;
        ColorMatrix warm = new ColorMatrix(new float[]{
                1 + 0.15f * w, 0, 0, 0, 12 * w,
                0, 1, 0, 0, 0,
                0, 0, 1 - 0.15f * w, 0, -12 * w,
                0, 0, 0, 1, 0});
        m.postConcat(sat);
        m.postConcat(warm);
        m.postConcat(bc);
        return m;
    }

    private static ColorMatrix filterMatrix(int f) {
        ColorMatrix m = new ColorMatrix();
        switch (f) {
            case 1:
                m.setSaturation(0);
                break;
            case 2:
                m.setSaturation(0);
                m.postConcat(new ColorMatrix(new float[]{
                        1.07f, 0, 0, 0, 18,
                        0, 0.95f, 0, 0, 6,
                        0, 0, 0.78f, 0, -6,
                        0, 0, 0, 1, 0}));
                break;
            case 3:
                m.setSaturation(1.4f);
                m.postConcat(new ColorMatrix(new float[]{
                        1.12f, 0, 0, 0, -10,
                        0, 1.12f, 0, 0, -10,
                        0, 0, 1.12f, 0, -10,
                        0, 0, 0, 1, 0}));
                break;
            case 4:
                m.set(new float[]{
                        1.1f, 0, 0, 0, 10,
                        0, 1.02f, 0, 0, 4,
                        0, 0, 0.88f, 0, -8,
                        0, 0, 0, 1, 0});
                break;
            case 5:
                m.set(new float[]{
                        0.9f, 0, 0, 0, -6,
                        0, 1.0f, 0, 0, 2,
                        0, 0, 1.12f, 0, 12,
                        0, 0, 0, 1, 0});
                break;
            case 6:
                m.setSaturation(0.55f);
                m.postConcat(new ColorMatrix(new float[]{
                        0.85f, 0, 0, 0, 38,
                        0, 0.8f, 0, 0, 30,
                        0, 0, 0.7f, 0, 22,
                        0, 0, 0, 1, 0}));
                break;
            default:
                break;
        }
        return m;
    }

    // --- saving ---

    private void askSave(View anchor) {
        if (rotated == null) return;
        if (tab == 0) crop = overlay.getCrop();
        if (!isEdited()) {
            Ui.toast(this, "Изменений нет");
            return;
        }
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add(0, 1, 0, "Сохранить копию");
        if (canReplace()) pm.getMenu().add(0, 2, 1, "Заменить оригинал");
        pm.setOnMenuItemClickListener(i -> {
            if (i.getItemId() == 1) save(false);
            else confirmReplace();
            return true;
        });
        pm.show();
    }

    /** HEIC can't be written back, and some other apps hand us read-only files. */
    private boolean canReplace() {
        String mime = item != null ? item.mime : "";
        boolean writableFormat = mime.equals("image/jpeg") || mime.equals("image/png") || mime.equals("image/webp");
        if (!writableFormat) return false;
        if (item.inStore()) return true; // we can ask MediaStore for write access
        return checkUriPermission(source, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void confirmReplace() {
        new AlertDialog.Builder(this)
                .setMessage("Заменить оригинал? Исходное фото будет перезаписано.")
                .setPositiveButton("Заменить", (d, w) -> {
                    if (item.inStore()) {
                        try {
                            startIntentSenderForResult(MediaStore.createWriteRequest(getContentResolver(),
                                    Collections.singletonList(item.uri)).getIntentSender(), RC_WRITE, null, 0, 0, 0);
                        } catch (Exception e) {
                            Ui.toast(this, "Не получилось");
                        }
                    } else {
                        save(true);
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    @Override
    protected void onActivityResult(int rc, int result, Intent data) {
        super.onActivityResult(rc, result, data);
        if (rc == RC_WRITE && result == RESULT_OK) save(true);
    }

    private void save(boolean replace) {
        progress.setVisibility(View.VISIBLE);
        saveButton.setEnabled(false);
        RectF c = new RectF(crop);
        ColorMatrix cm = colorMatrix();
        List<DrawOverlay.Shape> shapes = new ArrayList<>(draw.shapes);
        io.execute(() -> {
            File tmp = new File(getCacheDir(), "edit_out");
            Uri dest = null;
            String error = null;
            try {
                Bitmap full = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), source),
                        (d, info, s) -> d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE));
                Bitmap g = rotation == 0 && !flipped ? full
                        : Bitmap.createBitmap(full, 0, 0, full.getWidth(), full.getHeight(), geometry(full.getWidth(), full.getHeight()), true);
                if (g != full) full.recycle();
                Bitmap cut = cropBitmap(g, c);
                Bitmap out = Bitmap.createBitmap(cut.getWidth(), cut.getHeight(), Bitmap.Config.ARGB_8888);
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
                paint.setColorFilter(new ColorMatrixColorFilter(cm));
                Canvas canvas = new Canvas(out);
                canvas.drawBitmap(cut, 0, 0, paint);
                // Annotations go on top of the colour changes, in their own pure colours.
                Paint ink = new Paint();
                for (DrawOverlay.Shape s : shapes) DrawOverlay.draw(canvas, s, out.getWidth(), out.getHeight(), ink);
                if (cut != g) cut.recycle();
                g.recycle();

                String mime = replace ? item.mime : (item.mime.equals("image/png") ? "image/png" : "image/jpeg");
                Bitmap.CompressFormat fmt = mime.equals("image/png") ? Bitmap.CompressFormat.PNG
                        : mime.equals("image/webp") ? Bitmap.CompressFormat.WEBP_LOSSY : Bitmap.CompressFormat.JPEG;
                try (OutputStream os = new FileOutputStream(tmp)) {
                    out.compress(fmt, 95, os);
                }
                out.recycle();
                if (fmt == Bitmap.CompressFormat.JPEG) copyExif(tmp);
                dest = replace ? writeOver(tmp) : writeCopy(tmp, mime);
            } catch (OutOfMemoryError e) {
                error = "Фото слишком большое для этого телефона";
            } catch (Exception e) {
                Log.w(TAG, "save failed", e);
                error = "Не удалось сохранить";
            }
            tmp.delete();
            Uri d = dest;
            String err = error;
            main.post(() -> {
                progress.setVisibility(View.GONE);
                saveButton.setEnabled(true);
                if (err != null) {
                    Ui.toast(this, err);
                    return;
                }
                Ui.toast(this, replace ? "Оригинал заменён" : "Копия сохранена");
                setResult(RESULT_OK, new Intent().setData(d));
                finish();
            });
        });
    }

    /** Keep the date taken, camera and location; orientation is already baked into the pixels. */
    private void copyExif(File out) {
        try (InputStream in = getContentResolver().openInputStream(source)) {
            if (in == null) return;
            ExifInterface src = new ExifInterface(in);
            ExifInterface dst = new ExifInterface(out.getAbsolutePath());
            String[] tags = {ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
                    ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME,
                    ExifInterface.TAG_ISO_SPEED_RATINGS, ExifInterface.TAG_FOCAL_LENGTH,
                    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
                    ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
                    ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF};
            for (String t : tags) {
                String v = src.getAttribute(t);
                if (v != null) dst.setAttribute(t, v);
            }
            dst.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_NORMAL));
            dst.setAttribute(ExifInterface.TAG_SOFTWARE, "Галерея");
            dst.saveAttributes();
        } catch (Exception e) {
            Log.w(TAG, "exif copy skipped", e);
        }
    }

    private Uri writeOver(File tmp) throws IOException {
        try (InputStream in = new FileInputStream(tmp); OutputStream os = getContentResolver().openOutputStream(source, "wt")) {
            if (os == null) throw new IOException("no stream");
            copy(in, os);
        }
        return source;
    }

    private Uri writeCopy(File tmp, String mime) throws IOException {
        String name = item != null && !item.name.isEmpty() ? item.name : "photo.jpg";
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = mime.equals("image/png") ? ".png" : ".jpg";
        String rel = item != null ? item.relPath : "";
        // Images may only live under DCIM/ or Pictures/; anything else goes to Pictures/Edited.
        if (rel == null || !(rel.startsWith(Environment.DIRECTORY_DCIM + "/") || rel.startsWith(Environment.DIRECTORY_PICTURES + "/"))) {
            rel = Environment.DIRECTORY_PICTURES + "/Edited/";
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, base + "_edit" + ext);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
        if (uri == null) throw new IOException("insert failed");
        try (InputStream in = new FileInputStream(tmp); OutputStream os = getContentResolver().openOutputStream(uri)) {
            if (os == null) throw new IOException("no stream");
            copy(in, os);
        } catch (IOException | RuntimeException e) {
            getContentResolver().delete(uri, null, null);
            throw e;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        getContentResolver().update(uri, done, null, null);
        return uri;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    @Override
    public void onBackPressed() {
        if (tab == 0 && rotated != null) crop = overlay.getCrop();
        if (rotated != null && isEdited()) {
            new AlertDialog.Builder(this)
                    .setMessage("Выйти без сохранения?")
                    .setPositiveButton("Выйти", (d, w) -> finish())
                    .setNegativeButton("Остаться", null)
                    .show();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdown();
    }
}
