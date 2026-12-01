package home.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveOpenCallback;
import net.sf.sevenzipjbinding.ICryptoGetTextPassword;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IInStream;
import net.sf.sevenzipjbinding.ISeekableStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.simple.ISimpleInArchiveItem;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Browses ZIP / RAR / 7z archives, opens files inside them and extracts to Downloads. */
public class ArchiveActivity extends Activity {
    private static final String TAG = "Archive";

    /** One file inside the archive (folders are derived from paths). */
    private static final class Entry {
        final int index;
        final String path;
        final long size;
        final long time;
        final boolean encrypted;

        Entry(int index, String path, long size, long time, boolean encrypted) {
            this.index = index;
            this.path = path;
            this.size = size;
            this.time = time;
            this.encrypted = encrypted;
        }
    }

    /** A row in the current folder: either a sub-folder or a file. */
    private static final class Row {
        final String name;
        final Entry entry; // null for folders
        final int count;   // files inside, for folders

        Row(String name, Entry entry, int count) {
            this.name = name;
            this.entry = entry;
            this.count = count;
        }
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private Uri source;
    private String name = "archive";
    private ParcelFileDescriptor pfd;
    private File localCopy;
    private IInArchive archive;
    private String password;
    private final List<Entry> entries = new ArrayList<>();
    private String folder = "";
    private boolean busy;

    private TextView title, subtitle, empty;
    private ProgressBar progress;
    private RowsAdapter adapter;
    private RecyclerView list;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        source = getIntent().getData();
        if (source == null) {
            finish();
            return;
        }
        setContentView(buildUi());
        open();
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
        subtitle.setEllipsize(TextUtils.TruncateAt.START);
        titles.addView(subtitle);
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(barButton(R.drawable.ic_download, "Распаковать всё в Загрузки", v -> confirmExtractAll()));
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 60)));

        FrameLayout body = new FrameLayout(this);
        list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new RowsAdapter();
        list.setAdapter(adapter);
        body.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        empty = new TextView(this);
        empty.setTextColor(getColor(R.color.text2));
        empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(Ui.dp(this, 32), 0, Ui.dp(this, 32), 0);
        empty.setVisibility(View.GONE);
        body.addView(empty, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        progress = new ProgressBar(this);
        body.addView(progress, new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48), Gravity.CENTER));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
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

    private void setBusy(boolean b) {
        busy = b;
        progress.setVisibility(b ? View.VISIBLE : View.GONE);
    }

    // --- opening ---

    private void open() {
        setBusy(true);
        io.execute(() -> {
            String error = null;
            try {
                name = MediaRepo.single(this, source, null).name;
                if (name == null || name.isEmpty()) name = "archive";
                IInStream in = openStream();
                archive = openArchive(in);
                readEntries();
                PdfRecents.addIfReopenable(this, source, name);
            } catch (SecurityException e) {
                error = "Нет доступа к файлу. Откройте его заново.";
                PdfRecents.remove(this, source);
            } catch (NeedPasswordException e) {
                main.post(() -> {
                    setBusy(false);
                    askPassword(false, this::open);
                });
                return;
            } catch (Throwable e) {
                Log.w(TAG, "open failed", e);
                error = name.toLowerCase(Locale.ROOT).matches(".*\\.part\\d+\\.rar")
                        ? "Это часть многотомного архива. Такие пока не открываются."
                        : "Не удалось открыть архив. Возможно, он повреждён или это не архив.";
            }
            String err = error;
            main.post(() -> {
                if (isDestroyed()) return;
                setBusy(false);
                if (err != null) {
                    Ui.toast(this, err);
                    finish();
                    return;
                }
                showFolder("");
            });
        });
    }

    private static final class NeedPasswordException extends Exception {
    }

    /** Random access over the file descriptor; copies to cache when the provider only gives a pipe. */
    private IInStream openStream() throws IOException {
        pfd = getContentResolver().openFileDescriptor(source, "r");
        if (pfd == null) throw new IOException("no descriptor");
        FileChannel ch = new FileInputStream(pfd.getFileDescriptor()).getChannel();
        try {
            ch.position(0);
            ch.size();
            return new ChannelStream(ch);
        } catch (IOException e) {
            localCopy = new File(getCacheDir(), "archive_src");
            try (InputStream is = getContentResolver().openInputStream(source); OutputStream os = new FileOutputStream(localCopy)) {
                copy(is, os);
            }
            return new ChannelStream(new FileInputStream(localCopy).getChannel());
        }
    }

    private IInArchive openArchive(IInStream in) throws Exception {
        try {
            return SevenZip.openInArchive(null, in, new OpenCallback());
        } catch (SevenZipException e) {
            // Header-encrypted RAR/7z can't even be listed without the password.
            String msg = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            if (password == null && (msg.contains("password") || msg.contains("encrypt") || msg.contains("wrong"))) {
                throw new NeedPasswordException();
            }
            throw e;
        }
    }

    private final class OpenCallback implements IArchiveOpenCallback, ICryptoGetTextPassword {
        @Override
        public void setTotal(Long files, Long bytes) {
        }

        @Override
        public void setCompleted(Long files, Long bytes) {
        }

        @Override
        public String cryptoGetTextPassword() throws SevenZipException {
            if (password == null) throw new SevenZipException("password required");
            return password;
        }
    }

    private void readEntries() throws SevenZipException {
        entries.clear();
        for (ISimpleInArchiveItem item : archive.getSimpleInterface().getArchiveItems()) {
            if (item.isFolder()) continue;
            String path = item.getPath();
            if (path == null) continue;
            path = path.replace('\\', '/');
            if (path.startsWith("__MACOSX/") || path.endsWith(".DS_Store")) continue;
            Long size = item.getSize();
            java.util.Date t = item.getLastWriteTime();
            entries.add(new Entry(item.getItemIndex(), path, size != null ? size : 0, t != null ? t.getTime() : 0, item.isEncrypted()));
        }
        entries.sort((a, b) -> a.path.compareToIgnoreCase(b.path));
    }

    // --- browsing ---

    private void showFolder(String prefix) {
        folder = prefix;
        Map<String, Integer> folders = new LinkedHashMap<>();
        List<Row> files = new ArrayList<>();
        for (Entry e : entries) {
            if (!e.path.startsWith(prefix)) continue;
            String rest = e.path.substring(prefix.length());
            int slash = rest.indexOf('/');
            if (slash >= 0) folders.merge(rest.substring(0, slash), 1, Integer::sum);
            else files.add(new Row(rest, e, 0));
        }
        List<Row> rows = new ArrayList<>();
        for (Map.Entry<String, Integer> f : folders.entrySet()) rows.add(new Row(f.getKey(), null, f.getValue()));
        rows.addAll(files);
        adapter.setRows(rows);
        list.scrollToPosition(0);
        title.setText(name);
        subtitle.setText(prefix.isEmpty() ? Ui.files(entries.size()) : "/" + prefix);
        empty.setText("Архив пуст");
        empty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onBackPressed() {
        if (!folder.isEmpty()) {
            String f = folder.substring(0, folder.length() - 1);
            int slash = f.lastIndexOf('/');
            showFolder(slash >= 0 ? f.substring(0, slash + 1) : "");
            return;
        }
        super.onBackPressed();
    }

    // --- opening an entry ---

    private void openEntry(Entry e) {
        if (busy) return;
        setBusy(true);
        io.execute(() -> {
            File dir = new File(getCacheDir(), "archive/" + e.index);
            dir.mkdirs();
            File out = new File(dir, fileName(e.path));
            ExtractOperationResult r = extract(e, out);
            main.post(() -> {
                setBusy(false);
                if (r == ExtractOperationResult.WRONG_PASSWORD || (e.encrypted && r != ExtractOperationResult.OK)) {
                    askPassword(password != null, () -> openEntry(e));
                    return;
                }
                if (r != ExtractOperationResult.OK) {
                    Ui.toast(this, "Не удалось распаковать файл");
                    return;
                }
                launch(out);
            });
        });
    }

    private ExtractOperationResult extract(Entry e, File out) {
        try (FileOutputStream os = new FileOutputStream(out)) {
            ExtractOperationResult r = archive.getSimpleInterface().getArchiveItem(e.index).extractSlow(data -> {
                try {
                    os.write(data);
                } catch (IOException ex) {
                    throw new SevenZipException(ex);
                }
                return data.length;
            }, password);
            if (r != ExtractOperationResult.OK) out.delete();
            return r;
        } catch (Exception ex) {
            Log.w(TAG, "extract failed: " + e.path, ex);
            out.delete();
            return e.encrypted ? ExtractOperationResult.WRONG_PASSWORD : ExtractOperationResult.DATAERROR;
        }
    }

    private void launch(File f) {
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
        String mime = mimeOf(f.getName());
        Intent i;
        if (mime.equals("application/pdf")) {
            i = new Intent(this, PdfActivity.class).setData(uri);
        } else if (TextActivity.isText(f.getName(), mime)) {
            i = new Intent(this, TextActivity.class).setData(uri);
        } else if (isArchive(f.getName())) {
            i = new Intent(this, ArchiveActivity.class).setData(uri);
        } else if (mime.startsWith("image/")) {
            i = new Intent(Intent.ACTION_VIEW).setClass(this, ViewerActivity.class).setDataAndType(uri, mime);
        } else if (mime.startsWith("video/")) {
            i = new Intent(this, VideoActivity.class).setData(uri);
        } else {
            Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(Intent.createChooser(view, "Открыть в"));
            } catch (Exception e) {
                Ui.toast(this, "Нет подходящего приложения");
            }
            return;
        }
        startActivity(i);
    }

    private void askPassword(boolean wrong, Runnable then) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        FrameLayout wrap = new FrameLayout(this);
        int p = Ui.dp(this, 20);
        wrap.setPadding(p, Ui.dp(this, 8), p, 0);
        wrap.addView(input);
        new AlertDialog.Builder(this)
                .setTitle(wrong ? "Неверный пароль" : "Архив защищён паролем")
                .setView(wrap)
                .setPositiveButton("Открыть", (d, w) -> {
                    password = input.getText().toString();
                    then.run();
                })
                .setNegativeButton("Отмена", (d, w) -> {
                    if (archive == null) finish();
                })
                .setOnCancelListener(d -> {
                    if (archive == null) finish();
                })
                .show()
                .setCanceledOnTouchOutside(false);
    }

    // --- extract all ---

    private void confirmExtractAll() {
        if (busy || entries.isEmpty()) return;
        String base = baseName(name);
        new AlertDialog.Builder(this)
                .setTitle("Распаковать всё?")
                .setMessage(Ui.files(entries.size()) + " будут сохранены в папку «Download/" + base + "».")
                .setPositiveButton("Распаковать", (d, w) -> extractAll(base))
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void extractAll(String base) {
        setBusy(true);
        io.execute(() -> {
            int ok = 0, failed = 0;
            boolean wrongPassword = false;
            ContentResolver cr = getContentResolver();
            File tmp = new File(getCacheDir(), "extract_tmp");
            for (Entry e : entries) {
                ExtractOperationResult r = extract(e, tmp);
                if (r != ExtractOperationResult.OK) {
                    failed++;
                    if (r == ExtractOperationResult.WRONG_PASSWORD || e.encrypted) wrongPassword = true;
                    continue;
                }
                String dir = e.path.contains("/") ? e.path.substring(0, e.path.lastIndexOf('/') + 1) : "";
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(e.path));
                v.put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(e.path));
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + base + "/" + dir);
                Uri dest = null;
                try {
                    dest = cr.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
                    if (dest == null) throw new IOException("insert failed");
                    try (InputStream is = new FileInputStream(tmp); OutputStream os = cr.openOutputStream(dest)) {
                        copy(is, os);
                    }
                    ok++;
                } catch (Exception ex) {
                    Log.w(TAG, "save failed: " + e.path, ex);
                    if (dest != null) cr.delete(dest, null, null);
                    failed++;
                }
            }
            tmp.delete();
            int okF = ok, failedF = failed;
            boolean askAgain = wrongPassword && ok == 0;
            main.post(() -> {
                setBusy(false);
                if (askAgain) {
                    askPassword(password != null, () -> extractAll(base));
                    return;
                }
                Ui.toast(this, failedF == 0
                        ? "Готово: " + Ui.files(okF) + " в Download/" + base
                        : "Сохранено " + okF + ", не получилось " + failedF);
            });
        });
    }

    // --- helpers ---

    static boolean isArchive(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".7z") || n.endsWith(".tar")
                || n.endsWith(".gz") || n.endsWith(".tgz") || n.endsWith(".bz2") || n.endsWith(".xz");
    }

    static String mimeOf(String name) {
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return m != null ? m : "application/octet-stream";
    }

    private static String fileName(String path) {
        String n = path.substring(path.lastIndexOf('/') + 1);
        return n.isEmpty() ? "file" : n;
    }

    private static String baseName(String name) {
        String n = name.replaceAll("(?i)\\.(zip|rar|7z|tar|gz|tgz|bz2|xz)$", "");
        n = n.replace('/', '_').trim();
        return n.isEmpty() ? "archive" : n;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        if (in == null || out == null) throw new IOException("stream missing");
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.execute(() -> {
            try {
                if (archive != null) archive.close();
            } catch (Exception ignored) {
                // closing anyway
            }
            try {
                if (pfd != null) pfd.close();
            } catch (Exception ignored) {
                // closing anyway
            }
            if (localCopy != null) localCopy.delete();
        });
        io.shutdown();
    }

    /** IInStream over a seekable FileChannel. */
    private static final class ChannelStream implements IInStream {
        private final FileChannel ch;

        ChannelStream(FileChannel ch) {
            this.ch = ch;
        }

        @Override
        public long seek(long offset, int origin) throws SevenZipException {
            try {
                long pos;
                switch (origin) {
                    case ISeekableStream.SEEK_CUR:
                        pos = ch.position() + offset;
                        break;
                    case ISeekableStream.SEEK_END:
                        pos = ch.size() + offset;
                        break;
                    default:
                        pos = offset;
                }
                ch.position(pos);
                return pos;
            } catch (IOException e) {
                throw new SevenZipException(e);
            }
        }

        @Override
        public int read(byte[] data) throws SevenZipException {
            try {
                int n = ch.read(ByteBuffer.wrap(data));
                return Math.max(n, 0);
            } catch (IOException e) {
                throw new SevenZipException(e);
            }
        }

        public void close() throws IOException {
            ch.close();
        }
    }

    // --- list ---

    private final class RowsAdapter extends RecyclerView.Adapter<RowHolder> {
        private List<Row> rows = Collections.emptyList();

        void setRows(List<Row> r) {
            rows = r;
            notifyDataSetChanged();
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        @NonNull
        @Override
        public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            LinearLayout row = new LinearLayout(ArchiveActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int p = Ui.dp(ArchiveActivity.this, 16);
            row.setPadding(p, Ui.dp(ArchiveActivity.this, 10), p, Ui.dp(ArchiveActivity.this, 10));
            row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TypedValue tv = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            row.setBackgroundResource(tv.resourceId);
            ImageView icon = new ImageView(ArchiveActivity.this);
            row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(ArchiveActivity.this, 32), Ui.dp(ArchiveActivity.this, 32)));
            LinearLayout texts = new LinearLayout(ArchiveActivity.this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(Ui.dp(ArchiveActivity.this, 16), 0, 0, 0);
            TextView n = new TextView(ArchiveActivity.this);
            n.setTextColor(getColor(R.color.text));
            n.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            n.setSingleLine(true);
            n.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            texts.addView(n);
            TextView d = new TextView(ArchiveActivity.this);
            d.setTextColor(getColor(R.color.text2));
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            texts.addView(d);
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            RowHolder h = new RowHolder(row, icon, n, d);
            row.setOnClickListener(v -> {
                int pos = h.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) return;
                Row r = rows.get(pos);
                if (r.entry == null) showFolder(folder + r.name + "/");
                else openEntry(r.entry);
            });
            return h;
        }

        @Override
        public void onBindViewHolder(@NonNull RowHolder h, int pos) {
            Row r = rows.get(pos);
            h.name.setText(r.name);
            int icon, tint;
            if (r.entry == null) {
                icon = R.drawable.ic_folder;
                tint = getColor(R.color.accent);
                h.details.setText(Ui.files(r.count));
            } else {
                String mime = mimeOf(r.name);
                if (mime.equals("application/pdf")) {
                    icon = R.drawable.ic_pdf;
                    tint = 0xFFD93025;
                } else if (isArchive(r.name)) {
                    icon = R.drawable.ic_archive;
                    tint = 0xFFB0782B;
                } else if (mime.startsWith("image/")) {
                    icon = R.drawable.ic_photo;
                    tint = 0xFF1E8E3E;
                } else if (mime.startsWith("video/")) {
                    icon = R.drawable.ic_play_circle;
                    tint = 0xFF8E24AA;
                } else {
                    icon = R.drawable.ic_file;
                    tint = getColor(R.color.icon);
                }
                String details = Ui.size(r.entry.size);
                if (r.entry.time > 0) details += "  ·  " + Ui.fullDate(r.entry.time);
                if (r.entry.encrypted) details += "  ·  🔒";
                h.details.setText(details);
            }
            h.icon.setImageResource(icon);
            h.icon.setImageTintList(ColorStateList.valueOf(tint));
        }
    }

    private static final class RowHolder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name, details;

        RowHolder(View v, ImageView icon, TextView name, TextView details) {
            super(v);
            this.icon = icon;
            this.name = name;
            this.details = details;
        }
    }
}
