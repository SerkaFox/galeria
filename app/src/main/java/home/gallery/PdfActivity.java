package home.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.UriPermission;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PDF viewer and editor: fix text in place, add text, draw, highlight, rotate / delete / move
 * pages, save over the original or as a copy, share.
 */
public class PdfActivity extends Activity implements PdfPageView.Host {
    private static final String TAG = "Pdf";
    private static final int[] PEN_COLORS = {0xFF111111, 0xFF1E5BD8, 0xFFD93025};
    private static final int MARKER_COLOR = 0xFFFFD400;
    private static final float MAX_ZOOM = 5f;

    private interface Op {
        void run(File in, File out) throws Exception;
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService renderExec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 4)) {
        @Override
        protected int sizeOf(String k, Bitmap b) {
            return b.getAllocationByteCount();
        }
    };

    private Uri source;
    private String name = "document.pdf";
    private File dir, saved;
    private final List<File> versions = new ArrayList<>();
    private int counter, version;

    private PdfRenderer renderer;
    private ParcelFileDescriptor pfd;
    private float[] widths = new float[0], heights = new float[0];

    private int tool = PdfPageView.TOOL_VIEW;
    private int penColor = PEN_COLORS[0];
    private final Map<Integer, List<PdfDoc.Line>> lines = new HashMap<>();
    private final Map<Integer, List<PdfDoc.Stroke>> strokes = new TreeMap<>();
    private final List<int[]> strokeOrder = new ArrayList<>(); // page of each stroke, for undo

    private float zoom = 1f;
    private boolean busy;

    private PinchFrame pinch;
    private HorizontalScrollView hscroll;
    private RecyclerView list;
    private LinearLayoutManager layout;
    private PagesAdapter adapter;
    private TextView title, subtitle;
    private ImageButton undoButton;
    private LinearLayout toolbar;
    private ProgressBar progress;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        source = getIntent().getData();
        if (source == null) {
            finish();
            return;
        }
        PdfDoc.init(this);
        dir = new File(getCacheDir(), "pdf");
        deleteDir(dir);
        dir.mkdirs();
        setContentView(buildUi());
        setBusy(true);
        io.execute(() -> {
            try {
                String n = MediaRepo.single(this, source, "application/pdf").name;
                File f = nextFile();
                PdfDoc.copy(getContentResolver(), source, f);
                main.post(() -> {
                    if (isDestroyed()) return;
                    if (n != null && !n.isEmpty()) name = n.toLowerCase().endsWith(".pdf") ? n : n + ".pdf";
                    versions.add(f);
                    saved = f;
                    setBusy(false);
                    if (!openRenderer()) return;
                    rememberRecent();
                });
            } catch (SecurityException e) {
                Log.w(TAG, "no access", e);
                PdfRecents.remove(this, source);
                main.post(() -> {
                    Ui.toast(this, "Нет доступа к файлу. Откройте его заново через «Открыть PDF из файлов».");
                    finish();
                });
            } catch (Exception e) {
                Log.w(TAG, "open failed", e);
                main.post(() -> {
                    Ui.toast(this, "Не удалось открыть PDF");
                    finish();
                });
            }
        });
    }

    private void rememberRecent() {
        // Only remember documents we can open again later.
        boolean ours = MediaStore.AUTHORITY.equals(source.getAuthority());
        boolean persisted = false;
        for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
            if (p.getUri().equals(source)) persisted = true;
        }
        if (ours || persisted || "file".equals(source.getScheme())) PdfRecents.add(this, source, name);
    }

    // --- UI ---

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        top.addView(barButton(R.drawable.ic_back, "Назад", v -> onBackPressed()));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(this, 8), 0, 0, 0);
        title = new TextView(this);
        title.setTextColor(getColor(R.color.text));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titles.addView(title);
        subtitle = new TextView(this);
        subtitle.setTextColor(getColor(R.color.text2));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        titles.addView(subtitle);
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        undoButton = barButton(R.drawable.ic_undo, "Отменить", v -> undo());
        top.addView(undoButton);
        top.addView(barButton(R.drawable.ic_share, "Поделиться", v -> share()));
        top.addView(barButton(R.drawable.ic_more, "Ещё", this::showMenu));
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 60)));

        FrameLayout body = new FrameLayout(this);
        body.setBackgroundColor(getColor(R.color.placeholder));
        pinch = new PinchFrame(this);
        pinch.minFactor = 1f / MAX_ZOOM;
        pinch.maxFactor = MAX_ZOOM;
        hscroll = new HorizontalScrollView(this);
        hscroll.setFillViewport(true);
        hscroll.setHorizontalScrollBarEnabled(false);
        list = new RecyclerView(this);
        layout = new LinearLayoutManager(this);
        list.setLayoutManager(layout);
        list.setItemAnimator(null);
        int pad = Ui.dp(this, 8);
        list.setPadding(pad, pad, pad, pad);
        list.setClipToPadding(false);
        adapter = new PagesAdapter();
        list.setAdapter(adapter);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                updateTitle();
            }
        });
        hscroll.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        hscroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) applyListWidth();
        });
        pinch.addView(hscroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pinch.setListener(new PinchFrame.Listener() {
            @Override
            public void onPinchEnd(float factor, float fx, float fy) {
                setZoom(zoom * factor, fx, fy);
            }

            @Override
            public void onDoubleTap(float x, float y) {
                setZoom(zoom > 1.05f ? 1f : 2.5f, x, y);
            }
        });
        body.addView(pinch, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        progress = new ProgressBar(this);
        body.addView(progress, new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48), Gravity.CENTER));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(getColor(R.color.surface));
        toolbar.setElevation(Ui.dp(this, 8));
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 68)));
        buildToolbar();
        return root;
    }

    private ImageButton barButton(int icon, String label, View.OnClickListener click) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(icon);
        b.setImageTintList(ColorStateList.valueOf(getColor(R.color.icon)));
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

    private void toolButton(int icon, String label, View.OnClickListener click) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        b.setBackgroundResource(tv.resourceId);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(getColor(R.color.icon)));
        b.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24)));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setTextColor(getColor(R.color.text2));
        t.setPadding(0, Ui.dp(this, 4), 0, 0);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        b.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        b.setOnClickListener(click);
        toolbar.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
    }

    private void buildToolbar() {
        toolbar.removeAllViews();
        toolbar.setPadding(0, 0, 0, 0);
        if (tool == PdfPageView.TOOL_VIEW) {
            toolButton(R.drawable.ic_text, "Править", v -> setTool(PdfPageView.TOOL_EDIT_TEXT));
            toolButton(R.drawable.ic_add_text, "Надпись", v -> setTool(PdfPageView.TOOL_ADD_TEXT));
            toolButton(R.drawable.ic_edit, "Ручка", v -> setTool(PdfPageView.TOOL_PEN));
            toolButton(R.drawable.ic_marker, "Маркер", v -> setTool(PdfPageView.TOOL_MARKER));
            toolButton(R.drawable.ic_pages, "Страница", this::showPageMenu);
            return;
        }
        int p = Ui.dp(this, 16);
        toolbar.setPadding(p, 0, Ui.dp(this, 8), 0);
        TextView hint = new TextView(this);
        hint.setTextColor(getColor(R.color.text));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        hint.setMaxLines(2);
        switch (tool) {
            case PdfPageView.TOOL_EDIT_TEXT:
                hint.setText("Нажмите на строку, чтобы исправить");
                break;
            case PdfPageView.TOOL_ADD_TEXT:
                hint.setText("Нажмите, где написать");
                break;
            case PdfPageView.TOOL_PEN:
                hint.setText("Ручка");
                break;
            default:
                hint.setText("Маркер");
        }
        toolbar.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (tool == PdfPageView.TOOL_PEN) {
            for (int c : PEN_COLORS) {
                View dot = new View(this);
                dot.setBackgroundResource(R.drawable.check_bg);
                dot.setBackgroundTintList(ColorStateList.valueOf(c));
                dot.setScaleX(c == penColor ? 1.25f : 0.9f);
                dot.setScaleY(c == penColor ? 1.25f : 0.9f);
                dot.setOnClickListener(v -> {
                    penColor = c;
                    buildToolbar();
                });
                int s = Ui.dp(this, 26);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s);
                lp.setMargins(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
                toolbar.addView(dot, lp);
            }
        }
        if ((tool == PdfPageView.TOOL_PEN || tool == PdfPageView.TOOL_MARKER) && !strokeOrder.isEmpty()) {
            toolbar.addView(barButton(R.drawable.ic_undo, "Убрать последний штрих", v -> undoStroke()));
        }
        TextView done = new TextView(this);
        done.setText("Готово");
        done.setTextColor(getColor(R.color.accent));
        done.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        done.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        done.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        done.setOnClickListener(v -> finishTool(null));
        toolbar.addView(done);
    }

    private void setTool(int t) {
        tool = t;
        pinch.doubleTapEnabled = t == PdfPageView.TOOL_VIEW;
        buildToolbar();
        adapter.notifyDataSetChanged();
    }

    /** Leaves the current tool; pending ink is written into the document first. */
    private void finishTool(Runnable then) {
        if (strokes.isEmpty()) {
            setTool(PdfPageView.TOOL_VIEW);
            if (then != null) then.run();
            return;
        }
        Map<Integer, List<PdfDoc.Stroke>> pending = new TreeMap<>(strokes);
        apply((in, out) -> {
            File cur = in;
            int i = 0;
            for (Map.Entry<Integer, List<PdfDoc.Stroke>> e : pending.entrySet()) {
                File dst = ++i == pending.size() ? out : new File(dir, "ink" + i + ".pdf");
                PdfDoc.addStrokes(cur, dst, e.getKey(), e.getValue());
                if (cur != in) cur.delete();
                cur = dst;
            }
        }, () -> {
            strokes.clear();
            strokeOrder.clear();
            setTool(PdfPageView.TOOL_VIEW);
            if (then != null) then.run();
        });
    }

    private void updateTitle() {
        title.setText(name);
        int n = widths.length;
        subtitle.setText(n == 0 ? "" : "Стр. " + (currentPage() + 1) + " из " + n + (isDirty() ? "  ·  есть изменения" : ""));
        undoButton.setEnabled(versions.size() > 1);
        undoButton.setAlpha(versions.size() > 1 ? 1f : 0.35f);
    }

    private void setBusy(boolean b) {
        busy = b;
        progress.setVisibility(b ? View.VISIBLE : View.GONE);
    }

    private boolean isDirty() {
        return (!versions.isEmpty() && current() != saved) || !strokes.isEmpty();
    }

    private int currentPage() {
        View v = list.findChildViewUnder(list.getWidth() / 2f, hscroll.getHeight() / 2f);
        if (v == null) return Math.max(0, layout.findFirstVisibleItemPosition());
        int p = list.getChildAdapterPosition(v);
        return Math.max(0, p);
    }

    // --- document versions ---

    private File current() {
        return versions.get(versions.size() - 1);
    }

    private File nextFile() {
        return new File(dir, "v" + (counter++) + ".pdf");
    }

    private boolean openRenderer() {
        int first = layout.findFirstVisibleItemPosition();
        View fv = first >= 0 ? layout.findViewByPosition(first) : null;
        int offset = fv != null ? fv.getTop() : 0;
        synchronized (lock) {
            closeRenderer();
            try {
                pfd = ParcelFileDescriptor.open(current(), ParcelFileDescriptor.MODE_READ_ONLY);
                renderer = new PdfRenderer(pfd);
                int n = renderer.getPageCount();
                widths = new float[n];
                heights = new float[n];
                for (int i = 0; i < n; i++) {
                    try (PdfRenderer.Page p = renderer.openPage(i)) {
                        widths[i] = p.getWidth();
                        heights[i] = p.getHeight();
                    }
                }
            } catch (SecurityException e) {
                Ui.toast(this, "PDF защищён паролем — такие пока не открываются");
                finish();
                return false;
            } catch (Exception e) {
                Log.w(TAG, "renderer failed", e);
                Ui.toast(this, "Не удалось открыть PDF");
                finish();
                return false;
            }
        }
        version++;
        lines.clear();
        adapter.notifyDataSetChanged();
        if (first >= 0) layout.scrollToPositionWithOffset(Math.min(first, widths.length - 1), offset);
        updateTitle();
        return true;
    }

    private void closeRenderer() {
        if (renderer != null) renderer.close();
        renderer = null;
        try {
            if (pfd != null) pfd.close();
        } catch (Exception ignored) {
            // already closed
        }
        pfd = null;
    }

    private void apply(Op op, Runnable onSuccess) {
        if (busy || versions.isEmpty()) return;
        setBusy(true);
        File in = current(), out = nextFile();
        io.execute(() -> {
            Exception error = null;
            try {
                op.run(in, out);
            } catch (Exception e) {
                Log.w(TAG, "edit failed", e);
                error = e;
            }
            Exception err = error;
            main.post(() -> {
                if (isDestroyed()) return;
                setBusy(false);
                if (err != null) {
                    out.delete();
                    Ui.toast(this, "Не получилось изменить PDF");
                    return;
                }
                versions.add(out);
                openRenderer();
                if (onSuccess != null) onSuccess.run();
            });
        });
    }

    private void undo() {
        if (busy || versions.size() <= 1) return;
        File last = versions.remove(versions.size() - 1);
        last.delete();
        openRenderer();
    }

    // --- zoom ---

    private void applyListWidth() {
        int w = hscroll.getWidth();
        if (w == 0) return;
        ViewGroup.LayoutParams lp = list.getLayoutParams();
        lp.width = zoom <= 1.001f ? ViewGroup.LayoutParams.MATCH_PARENT : Math.round(w * zoom);
        list.setLayoutParams(lp);
        adapter.notifyDataSetChanged();
    }

    private void setZoom(float z, float fx, float fy) {
        z = Math.max(1f, Math.min(MAX_ZOOM, z));
        float ratio = z / zoom;
        if (Math.abs(ratio - 1f) < 0.01f) return;
        int first = layout.findFirstVisibleItemPosition();
        View fv = first >= 0 ? layout.findViewByPosition(first) : null;
        int top = fv != null ? fv.getTop() : 0;
        int sx = hscroll.getScrollX();
        zoom = z;
        applyListWidth();
        if (first >= 0) layout.scrollToPositionWithOffset(first, Math.round((top - fy) * ratio + fy));
        hscroll.post(() -> hscroll.scrollTo(Math.round((sx + fx) * ratio - fx), 0));
    }

    private int targetWidth() {
        int w = zoom <= 1.001f ? hscroll.getWidth() : Math.round(hscroll.getWidth() * zoom);
        return Math.max(200, Math.min(w - Ui.dp(this, 16), 2600));
    }

    // --- PdfPageView.Host ---

    @Override
    public int tool() {
        return tool;
    }

    @Override
    public PdfDoc.Stroke newStroke() {
        return tool == PdfPageView.TOOL_MARKER ? new PdfDoc.Stroke(MARKER_COLOR, 14f, true) : new PdfDoc.Stroke(penColor, 2.2f, false);
    }

    @Override
    public void onStrokeFinished(int page, PdfDoc.Stroke s) {
        List<PdfDoc.Stroke> l = strokes.get(page);
        if (l == null) {
            l = new ArrayList<>();
            strokes.put(page, l);
        }
        l.add(s);
        strokeOrder.add(new int[]{page});
        adapter.notifyItemChanged(page);
        if (strokeOrder.size() == 1) buildToolbar();
        updateTitle();
    }

    private void undoStroke() {
        if (strokeOrder.isEmpty()) return;
        int page = strokeOrder.remove(strokeOrder.size() - 1)[0];
        List<PdfDoc.Stroke> l = strokes.get(page);
        if (l != null && !l.isEmpty()) l.remove(l.size() - 1);
        if (l != null && l.isEmpty()) strokes.remove(page);
        adapter.notifyItemChanged(page);
        if (strokeOrder.isEmpty()) buildToolbar();
        updateTitle();
    }

    @Override
    public void onTap(PdfPageView view, float px, float py) {
        int page = view.page;
        if (tool == PdfPageView.TOOL_ADD_TEXT) {
            askAddText(page, px, py);
            return;
        }
        if (tool != PdfPageView.TOOL_EDIT_TEXT) return;
        List<PdfDoc.Line> ls = lines.get(page);
        if (ls == null) {
            Ui.toast(this, "Ищу текст на странице…");
            return;
        }
        if (ls.isEmpty()) {
            Ui.toast(this, "На этой странице нет текста — она как картинка. Используйте «Надпись».");
            return;
        }
        PdfDoc.Line hit = null;
        float best = Float.MAX_VALUE;
        for (PdfDoc.Line l : ls) {
            RectF b = new RectF(l.box);
            b.inset(-4, -4);
            if (!b.contains(px, py)) continue;
            float d = Math.abs(b.centerY() - py);
            if (d < best) {
                best = d;
                hit = l;
            }
        }
        if (hit == null) {
            Ui.toast(this, "Нажмите прямо на строку текста");
            return;
        }
        askEditLine(page, hit);
    }

    private void askEditLine(int page, PdfDoc.Line line) {
        EditText input = new EditText(this);
        input.setText(line.text);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSelection(line.text.length());
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("Исправить текст")
                .setView(padded(input))
                .setPositiveButton("Заменить", (di, w) -> {
                    String text = input.getText().toString();
                    if (text.equals(line.text)) return;
                    apply((in, out) -> PdfDoc.replaceText(in, out, page, line, text, 0xFF111111), null);
                })
                .setNeutralButton("Стереть", (di, w) -> apply((in, out) -> PdfDoc.replaceText(in, out, page, line, "", 0), null))
                .setNegativeButton("Отмена", null)
                .create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
    }

    private void askAddText(int page, float px, float py) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText input = new EditText(this);
        input.setHint("Текст");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        box.addView(input);
        RadioGroup sizes = new RadioGroup(this);
        sizes.setOrientation(RadioGroup.HORIZONTAL);
        String[] labels = {"Мелкий", "Средний", "Крупный"};
        float[] values = {9f, 12f, 18f};
        for (int i = 0; i < labels.length; i++) {
            RadioButton r = new RadioButton(this);
            r.setText(labels[i]);
            r.setId(View.generateViewId());
            r.setTag(values[i]);
            sizes.addView(r);
            if (i == 1) r.setChecked(true);
        }
        box.addView(sizes);
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("Надпись")
                .setView(padded(box))
                .setPositiveButton("Добавить", (di, w) -> {
                    String text = input.getText().toString();
                    if (text.trim().isEmpty()) return;
                    View checked = sizes.findViewById(sizes.getCheckedRadioButtonId());
                    float size = checked != null ? (float) checked.getTag() : 12f;
                    apply((in, out) -> PdfDoc.addText(in, out, page, px, py + size * 0.35f, size, text, penColor), null);
                })
                .setNegativeButton("Отмена", null)
                .create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
    }

    private View padded(View v) {
        FrameLayout f = new FrameLayout(this);
        int p = Ui.dp(this, 20);
        f.setPadding(p, Ui.dp(this, 8), p, 0);
        f.addView(v);
        return f;
    }

    // --- pages ---

    private void showPageMenu(View anchor) {
        if (widths.length == 0) return;
        int page = currentPage();
        PopupMenu pm = new PopupMenu(this, anchor);
        Menu m = pm.getMenu();
        m.add(0, 1, 0, "Повернуть страницу " + (page + 1));
        if (page > 0) m.add(0, 2, 1, "Переместить выше");
        if (page < widths.length - 1) m.add(0, 3, 2, "Переместить ниже");
        if (widths.length > 1) m.add(0, 4, 3, "Удалить страницу " + (page + 1));
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    apply((in, out) -> PdfDoc.rotatePage(in, out, page), null);
                    break;
                case 2:
                    apply((in, out) -> PdfDoc.movePage(in, out, page, page - 1), () -> layout.scrollToPosition(page - 1));
                    break;
                case 3:
                    apply((in, out) -> PdfDoc.movePage(in, out, page, page + 1), () -> layout.scrollToPosition(page + 1));
                    break;
                case 4:
                    new AlertDialog.Builder(this)
                            .setMessage("Удалить страницу " + (page + 1) + "? Это можно отменить кнопкой «Отменить».")
                            .setPositiveButton("Удалить", (d, w) -> apply((in, out) -> PdfDoc.deletePage(in, out, page), null))
                            .setNegativeButton("Отмена", null)
                            .show();
                    break;
            }
            return true;
        });
        pm.show();
    }

    // --- save / share ---

    private void showMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add(0, 1, 0, "Сохранить");
        pm.getMenu().add(0, 2, 1, "Сохранить копию");
        pm.setOnMenuItemClickListener(item -> {
            finishTool(() -> save(item.getItemId() == 2, null));
            return true;
        });
        pm.show();
    }

    private void save(boolean asCopy, Runnable then) {
        if (versions.isEmpty()) return;
        File f = current();
        setBusy(true);
        io.execute(() -> {
            Uri dest = null;
            // Files unpacked from an archive live in our cache: "saving over" them would lose the edit.
            boolean temporary = (getPackageName() + ".files").equals(source.getAuthority());
            if (!asCopy && !temporary) {
                try (OutputStream out = getContentResolver().openOutputStream(source, "wt")) {
                    PdfDoc.copy(f, out);
                    dest = source;
                } catch (Exception e) {
                    Log.i(TAG, "original is read-only, saving a copy", e);
                }
            }
            String copyName = null;
            if (dest == null) {
                try {
                    String base = name.toLowerCase().endsWith(".pdf") ? name.substring(0, name.length() - 4) : name;
                    copyName = base + " (изм.).pdf";
                    dest = PdfDoc.saveToDocuments(this, f, copyName);
                } catch (Exception e) {
                    Log.w(TAG, "save copy failed", e);
                }
            }
            Uri d = dest;
            String cn = copyName;
            main.post(() -> {
                setBusy(false);
                if (d == null) {
                    Ui.toast(this, "Не удалось сохранить");
                    return;
                }
                saved = f;
                if (d.equals(source)) {
                    Ui.toast(this, "Сохранено");
                } else {
                    PdfRecents.add(this, d, cn);
                    Ui.toast(this, (asCopy ? "" : "Оригинал изменить нельзя. ") + "Копия сохранена в Documents/Галерея");
                }
                updateTitle();
                if (then != null) then.run();
            });
        });
    }

    private void share() {
        finishTool(() -> {
            try {
                File outDir = new File(getCacheDir(), "share");
                outDir.mkdirs();
                File f = new File(outDir, name);
                try (OutputStream out = new FileOutputStream(f)) {
                    PdfDoc.copy(current(), out);
                }
                Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
                Intent i = new Intent(Intent.ACTION_SEND).setType("application/pdf")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(i, null));
            } catch (Exception e) {
                Log.w(TAG, "share failed", e);
                Ui.toast(this, "Не удалось поделиться");
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (tool != PdfPageView.TOOL_VIEW && strokes.isEmpty()) {
            setTool(PdfPageView.TOOL_VIEW);
            return;
        }
        if (!isDirty()) {
            super.onBackPressed();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Сохранить изменения?")
                .setPositiveButton("Сохранить", (d, w) -> finishTool(() -> save(false, this::finish)))
                .setNeutralButton("Не сохранять", (d, w) -> finish())
                .setNegativeButton("Отмена", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
        renderExec.shutdownNow();
        synchronized (lock) {
            closeRenderer();
        }
        cache.evictAll();
        if (isFinishing()) deleteDir(dir);
    }

    private static void deleteDir(File d) {
        File[] files = d.listFiles();
        if (files != null) for (File f : files) f.delete();
    }

    // --- rendering ---

    private Bitmap renderPage(int index, int px) {
        synchronized (lock) {
            if (renderer == null || index >= renderer.getPageCount()) return null;
            try (PdfRenderer.Page p = renderer.openPage(index)) {
                int h = Math.max(1, Math.round(px * p.getHeight() / (float) p.getWidth()));
                Bitmap b = Bitmap.createBitmap(px, h, Bitmap.Config.ARGB_8888);
                b.eraseColor(Color.WHITE);
                p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return b;
            } catch (Exception e) {
                Log.w(TAG, "render failed", e);
                return null;
            }
        }
    }

    private void loadLines(int page) {
        if (lines.containsKey(page)) return;
        lines.put(page, null);
        File f = current();
        int v = version;
        io.execute(() -> {
            List<PdfDoc.Line> found;
            try {
                found = PdfDoc.lines(f, page);
            } catch (Exception e) {
                Log.w(TAG, "text extraction failed", e);
                found = new ArrayList<>();
            }
            List<PdfDoc.Line> result = found;
            main.post(() -> {
                if (isDestroyed() || v != version) return;
                lines.put(page, result);
                adapter.notifyItemChanged(page);
            });
        });
    }

    private final class PagesAdapter extends RecyclerView.Adapter<PageHolder> {
        @Override
        public int getItemCount() {
            return widths.length;
        }

        @NonNull
        @Override
        public PageHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            PdfPageView v = new PdfPageView(PdfActivity.this, PdfActivity.this);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(PdfActivity.this, 8);
            v.setLayoutParams(lp);
            v.setElevation(Ui.dp(PdfActivity.this, 1));
            return new PageHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull PageHolder h, int pos) {
            PdfPageView v = h.view;
            v.bind(pos, widths[pos], heights[pos], version);
            v.setStrokes(strokes.get(pos));
            if (tool == PdfPageView.TOOL_EDIT_TEXT) {
                loadLines(pos);
                v.setLines(lines.get(pos));
            } else {
                v.setLines(null);
            }
            int px = targetWidth();
            String key = version + ":" + pos + ":" + px;
            v.setTag(key);
            Bitmap cached = cache.get(key);
            if (cached != null) {
                v.setBitmap(cached);
                return;
            }
            renderExec.execute(() -> {
                if (!key.equals(v.getTag())) return;
                Bitmap b = renderPage(pos, px);
                if (b == null) return;
                cache.put(key, b);
                main.post(() -> {
                    if (key.equals(v.getTag())) v.setBitmap(b);
                });
            });
        }
    }

    private static final class PageHolder extends RecyclerView.ViewHolder {
        final PdfPageView view;

        PageHolder(PdfPageView v) {
            super(v);
            view = v;
        }
    }
}
