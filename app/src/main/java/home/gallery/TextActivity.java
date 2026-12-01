package home.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.noties.markwon.Markwon;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.ext.tables.TablePlugin;
import io.noties.markwon.ext.tasklist.TaskListPlugin;
import io.noties.markwon.linkify.LinkifyPlugin;

/** Reader and editor for .txt and .md files. */
public class TextActivity extends Activity {
    private static final String TAG = "Text";
    private static final int MAX_BYTES = 20 * 1024 * 1024;
    private static final Charset CP1251 = Charset.forName("windows-1251");

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private Uri source;
    private String name = "text.txt";
    private Charset charset = StandardCharsets.UTF_8;
    private byte[] bom = new byte[0];
    private String text = "";
    private boolean markdown, editing, dirty, showSource, truncated;
    private float fontSp;

    private Markwon markwon;
    private TextView title, subtitle, reader;
    private EditText editor;
    private ScrollView readerScroll;
    private ImageButton editButton, sourceButton;
    private ProgressBar progress;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        source = getIntent().getData();
        if (source == null) {
            finish();
            return;
        }
        prefs = getSharedPreferences("text", MODE_PRIVATE);
        fontSp = prefs.getFloat("size", 17f);
        setContentView(buildUi());
        load();
    }

    static boolean isText(String name, String mime) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".markdown") || n.endsWith(".log")
                || n.endsWith(".csv") || n.endsWith(".json") || n.endsWith(".xml") || n.endsWith(".ini")
                || (mime != null && mime.startsWith("text/"));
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
        subtitle.setSingleLine(true);
        titles.addView(subtitle);
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sourceButton = barButton(R.drawable.ic_text, "Исходный текст / оформление", v -> toggleSource());
        sourceButton.setVisibility(View.GONE);
        top.addView(sourceButton);
        editButton = barButton(R.drawable.ic_edit, "Редактировать", v -> {
            if (editing) save(false, null);
            else startEditing();
        });
        top.addView(editButton);
        top.addView(barButton(R.drawable.ic_more, "Ещё", this::showMenu));
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 60)));

        FrameLayout body = new FrameLayout(this);
        int pad = Ui.dp(this, 18);
        readerScroll = new ScrollView(this);
        readerScroll.setFillViewport(true);
        reader = new TextView(this);
        reader.setTextColor(getColor(R.color.text));
        reader.setPadding(pad, Ui.dp(this, 8), pad, Ui.dp(this, 32));
        reader.setLineSpacing(0, 1.25f);
        readerScroll.addView(reader);
        body.addView(readerScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        editor = new EditText(this);
        editor.setBackground(null);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextColor(getColor(R.color.text));
        editor.setPadding(pad, Ui.dp(this, 8), pad, Ui.dp(this, 32));
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editor.setHorizontallyScrolling(false);
        editor.setVisibility(View.GONE);
        editor.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (editing && !dirty) {
                    dirty = true;
                    updateTitle();
                }
            }
        });
        body.addView(editor, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        progress = new ProgressBar(this);
        body.addView(progress, new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48), Gravity.CENTER));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        applyFontSize();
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

    private void updateTitle() {
        title.setText(name);
        String enc = charset.equals(StandardCharsets.UTF_8) ? "UTF-8" : charset.equals(CP1251) ? "Windows-1251" : charset.name();
        String sub = (markdown ? "Markdown" : "Текст") + "  ·  " + enc;
        if (truncated) sub += "  ·  показано начало";
        if (editing) sub = (dirty ? "Есть изменения" : "Редактирование") + "  ·  " + enc;
        subtitle.setText(sub);
        editButton.setImageResource(editing ? R.drawable.ic_save : R.drawable.ic_edit);
        editButton.setContentDescription(editing ? "Сохранить" : "Редактировать");
        sourceButton.setVisibility(markdown && !editing ? View.VISIBLE : View.GONE);
    }

    private void applyFontSize() {
        reader.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSp);
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSp);
    }

    // --- loading ---

    private void load() {
        io.execute(() -> {
            String error = null;
            try {
                MediaItem info = MediaRepo.single(this, source, getIntent().getType());
                if (info.name != null && !info.name.isEmpty()) name = info.name;
                byte[] bytes = readAll();
                text = decode(bytes);
                String n = name.toLowerCase(Locale.ROOT);
                markdown = n.endsWith(".md") || n.endsWith(".markdown") || "text/markdown".equals(info.mime) || "text/x-markdown".equals(info.mime);
                PdfRecents.addIfReopenable(this, source, name);
            } catch (SecurityException e) {
                error = "Нет доступа к файлу. Откройте его заново.";
                PdfRecents.remove(this, source);
            } catch (Exception e) {
                Log.w(TAG, "load failed", e);
                error = "Не удалось открыть файл";
            }
            String err = error;
            main.post(() -> {
                if (isDestroyed()) return;
                progress.setVisibility(View.GONE);
                if (err != null) {
                    Ui.toast(this, err);
                    finish();
                    return;
                }
                render();
                updateTitle();
            });
        });
    }

    private byte[] readAll() throws IOException {
        try (InputStream in = getContentResolver().openInputStream(source)) {
            if (in == null) throw new IOException("no stream");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() + n > MAX_BYTES) {
                    out.write(buf, 0, MAX_BYTES - out.size());
                    truncated = true;
                    break;
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** UTF-8 (with or without BOM), UTF-16 by BOM, otherwise Windows-1251 — the usual suspect for Russian .txt. */
    private String decode(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            bom = new byte[]{b[0], b[1], b[2]};
            charset = StandardCharsets.UTF_8;
            return new String(b, 3, b.length - 3, charset);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            charset = StandardCharsets.UTF_16LE;
            bom = new byte[]{b[0], b[1]};
            return new String(b, 2, b.length - 2, charset);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            charset = StandardCharsets.UTF_16BE;
            bom = new byte[]{b[0], b[1]};
            return new String(b, 2, b.length - 2, charset);
        }
        try {
            String s = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b)).toString();
            charset = StandardCharsets.UTF_8;
            return s;
        } catch (CharacterCodingException e) {
            // A file cut off at MAX_BYTES may end mid-character; that alone shouldn't flip the encoding.
            if (truncated) {
                charset = StandardCharsets.UTF_8;
                return new String(b, StandardCharsets.UTF_8);
            }
            charset = CP1251;
            return new String(b, CP1251);
        }
    }

    private void render() {
        if (markdown && !showSource) {
            if (markwon == null) {
                markwon = Markwon.builder(this)
                        .usePlugin(TablePlugin.create(this))
                        .usePlugin(StrikethroughPlugin.create())
                        .usePlugin(TaskListPlugin.create(this))
                        .usePlugin(LinkifyPlugin.create())
                        .build();
            }
            reader.setTypeface(Typeface.DEFAULT);
            reader.setTextIsSelectable(false);
            markwon.setMarkdown(reader, text);
        } else {
            reader.setTypeface(markdown ? Typeface.MONOSPACE : Typeface.SERIF);
            reader.setText(text);
            reader.setTextIsSelectable(true);
        }
    }

    private void toggleSource() {
        showSource = !showSource;
        render();
        Ui.toast(this, showSource ? "Исходный текст" : "Оформленный вид");
    }

    // --- editing ---

    private void startEditing() {
        if (truncated) {
            Ui.toast(this, "Файл слишком большой для редактирования");
            return;
        }
        editing = true;
        dirty = false;
        editor.setTypeface(markdown ? Typeface.MONOSPACE : Typeface.DEFAULT);
        editor.setText(text);
        dirty = false;
        readerScroll.setVisibility(View.GONE);
        editor.setVisibility(View.VISIBLE);
        editor.requestFocus();
        getSystemService(InputMethodManager.class).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
        updateTitle();
    }

    private void stopEditing() {
        editing = false;
        dirty = false;
        editor.setVisibility(View.GONE);
        readerScroll.setVisibility(View.VISIBLE);
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(editor.getWindowToken(), 0);
        render();
        updateTitle();
    }

    private void save(boolean asCopy, Runnable then) {
        String content = editing ? editor.getText().toString() : text;
        progress.setVisibility(View.VISIBLE);
        io.execute(() -> {
            byte[] body = content.getBytes(charset);
            byte[] data = new byte[bom.length + body.length];
            System.arraycopy(bom, 0, data, 0, bom.length);
            System.arraycopy(body, 0, data, bom.length, body.length);
            Uri dest = null;
            boolean temporary = (getPackageName() + ".files").equals(source.getAuthority());
            if (!asCopy && !temporary) {
                try (OutputStream out = getContentResolver().openOutputStream(source, "wt")) {
                    if (out == null) throw new IOException("no stream");
                    out.write(data);
                    dest = source;
                } catch (Exception e) {
                    Log.i(TAG, "original is read-only, saving a copy", e);
                }
            }
            if (dest == null) {
                try {
                    dest = saveCopy(data);
                } catch (Exception e) {
                    Log.w(TAG, "save copy failed", e);
                }
            }
            Uri d = dest;
            main.post(() -> {
                progress.setVisibility(View.GONE);
                if (d == null) {
                    Ui.toast(this, "Не удалось сохранить");
                    return;
                }
                text = content;
                if (d.equals(source)) Ui.toast(this, "Сохранено");
                else Ui.toast(this, (asCopy ? "" : "Оригинал изменить нельзя. ") + "Копия сохранена в Documents/Галерея");
                if (editing) stopEditing();
                if (then != null) then.run();
            });
        });
    }

    private Uri saveCopy(byte[] data) throws IOException {
        int dot = name.lastIndexOf('.');
        String copyName = (dot > 0 ? name.substring(0, dot) : name) + " (изм.)" + (dot > 0 ? name.substring(dot) : ".txt");
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, copyName);
        v.put(MediaStore.MediaColumns.MIME_TYPE, markdown ? "text/markdown" : "text/plain");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Галерея");
        Uri uri = getContentResolver().insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
        if (uri == null) throw new IOException("insert failed");
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IOException("no stream");
            out.write(data);
        }
        PdfRecents.add(this, uri, copyName);
        return uri;
    }

    // --- menu ---

    private void showMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add(0, 1, 0, "Крупнее шрифт");
        pm.getMenu().add(0, 2, 1, "Мельче шрифт");
        pm.getMenu().add(0, 3, 2, "Поделиться");
        if (!editing) pm.getMenu().add(0, 4, 3, "Открыть как Windows-1251 / UTF-8");
        pm.getMenu().add(0, 5, 4, "Сохранить копию");
        if (editing) pm.getMenu().add(0, 6, 5, "Отменить правку");
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                case 2:
                    fontSp = Math.max(11f, Math.min(32f, fontSp + (item.getItemId() == 1 ? 2f : -2f)));
                    prefs.edit().putFloat("size", fontSp).apply();
                    applyFontSize();
                    break;
                case 3:
                    share();
                    break;
                case 4:
                    switchEncoding();
                    break;
                case 5:
                    save(true, null);
                    break;
                case 6:
                    stopEditing();
                    break;
            }
            return true;
        });
        pm.show();
    }

    /** Manual override for when the automatic guess picked the wrong encoding. */
    private void switchEncoding() {
        progress.setVisibility(View.VISIBLE);
        Charset next = charset.equals(CP1251) ? StandardCharsets.UTF_8 : CP1251;
        io.execute(() -> {
            try {
                byte[] b = readAll();
                String s = new String(b, bom.length, b.length - bom.length, next);
                main.post(() -> {
                    progress.setVisibility(View.GONE);
                    charset = next;
                    text = s;
                    render();
                    updateTitle();
                });
            } catch (Exception e) {
                main.post(() -> progress.setVisibility(View.GONE));
            }
        });
    }

    private void share() {
        try {
            File dir = new File(getCacheDir(), "share");
            dir.mkdirs();
            File f = new File(dir, name);
            try (OutputStream out = new FileOutputStream(f)) {
                out.write(bom);
                out.write((editing ? editor.getText().toString() : text).getBytes(charset));
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
            Intent i = new Intent(Intent.ACTION_SEND).setType(markdown ? "text/markdown" : "text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, null));
        } catch (Exception e) {
            Log.w(TAG, "share failed", e);
            Ui.toast(this, "Не удалось поделиться");
        }
    }

    @Override
    public void onBackPressed() {
        if (editing && dirty) {
            new AlertDialog.Builder(this)
                    .setTitle("Сохранить изменения?")
                    .setPositiveButton("Сохранить", (d, w) -> save(false, null))
                    .setNeutralButton("Не сохранять", (d, w) -> stopEditing())
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        if (editing) {
            stopEditing();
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
