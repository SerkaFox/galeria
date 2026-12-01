package home.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Everything that changes files goes through MediaStore requests, so it works without broad storage
 * access: Android shows its own confirmation unless the user granted "media management".
 */
final class MediaActions {
    static final int RC_TRASH = 101, RC_RESTORE = 102, RC_DELETE = 103, RC_FAVORITE = 104,
            RC_UNFAVORITE = 105, RC_WRITE = 106, RC_EDIT = 107;

    private static final String TAG = "MediaActions";
    private static final ExecutorService io = Executors.newSingleThreadExecutor();

    // The request in flight. Only one system confirmation can be on screen at a time.
    private static List<MediaItem> pending = Collections.emptyList();
    private static List<ContentValues> pendingValues = Collections.emptyList();

    private MediaActions() {
    }

    // --- MediaStore requests ---

    static void trash(Activity a, List<MediaItem> items) {
        if (items.isEmpty()) return;
        request(a, items, MediaStore.createTrashRequest(a.getContentResolver(), uris(items), true), RC_TRASH);
    }

    static void restore(Activity a, List<MediaItem> items) {
        if (items.isEmpty()) return;
        request(a, items, MediaStore.createTrashRequest(a.getContentResolver(), uris(items), false), RC_RESTORE);
    }

    static void deleteForever(Activity a, List<MediaItem> items) {
        if (items.isEmpty()) return;
        request(a, items, MediaStore.createDeleteRequest(a.getContentResolver(), uris(items)), RC_DELETE);
    }

    static void favorite(Activity a, List<MediaItem> items, boolean on) {
        if (items.isEmpty()) return;
        request(a, items, MediaStore.createFavoriteRequest(a.getContentResolver(), uris(items), on),
                on ? RC_FAVORITE : RC_UNFAVORITE);
    }

    private static void write(Activity a, List<MediaItem> items, List<ContentValues> values) {
        if (items.isEmpty()) return;
        request(a, items, MediaStore.createWriteRequest(a.getContentResolver(), uris(items)), RC_WRITE);
        pendingValues = values;
    }

    private static void request(Activity a, List<MediaItem> items, PendingIntent pi, int rc) {
        pending = new ArrayList<>(items);
        pendingValues = Collections.emptyList();
        try {
            a.startIntentSenderForResult(pi.getIntentSender(), rc, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException e) {
            Ui.toast(a, "Не получилось");
        }
    }

    /**
     * Call from onActivityResult. Returns the items an approved request touched; null if the request
     * was not ours or the user said no. Rename / move finish asynchronously and then run afterWrite.
     */
    static List<MediaItem> onResult(Activity a, int rc, int result, Runnable afterWrite) {
        if (rc < RC_TRASH || rc > RC_EDIT) return null;
        List<MediaItem> items = pending;
        List<ContentValues> values = pendingValues;
        pending = Collections.emptyList();
        pendingValues = Collections.emptyList();
        if (result != Activity.RESULT_OK) return null;
        if (rc == RC_FAVORITE || rc == RC_UNFAVORITE) {
            for (MediaItem m : items) m.favorite = rc == RC_FAVORITE;
        } else if (rc == RC_WRITE) {
            applyWrites(a, items, values, afterWrite);
        } else if (rc == RC_EDIT && !items.isEmpty()) {
            launchEditor(a, items.get(0), true);
        }
        return items;
    }

    private static void applyWrites(Activity a, List<MediaItem> items, List<ContentValues> values, Runnable done) {
        Context app = a.getApplicationContext();
        io.execute(() -> {
            int failed = 0;
            for (int i = 0; i < items.size() && i < values.size(); i++) {
                MediaItem m = items.get(i);
                try {
                    if (app.getContentResolver().update(m.uri, values.get(i), null, null) < 1) {
                        failed++;
                    } else {
                        MediaItem fresh = MediaRepo.single(app, m.uri, null);
                        if (fresh.inStore()) m.copyFrom(fresh);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "update failed for " + m.uri, e);
                    failed++;
                }
            }
            int f = failed;
            a.runOnUiThread(() -> {
                if (f > 0) Ui.toast(app, f == items.size() ? "Не получилось" : "Не получилось для " + f + " файлов");
                if (done != null) done.run();
            });
        });
    }

    static boolean canSkipConfirmation(Context c) {
        return Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(c);
    }

    static void askMediaManagement(Activity a) {
        if (Build.VERSION.SDK_INT < 31) return;
        new AlertDialog.Builder(a)
                .setTitle("Без лишних подтверждений")
                .setMessage("Android спрашивает подтверждение на каждое удаление, перемещение и избранное. "
                        + "Если разрешить галерее «Управление медиафайлами», это будет происходить сразу. "
                        + "Удалённое всё равно попадает в корзину на 30 дней.")
                .setPositiveButton("Открыть настройки", (d, w) -> {
                    try {
                        a.startActivity(new Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA,
                                Uri.parse("package:" + a.getPackageName())));
                    } catch (ActivityNotFoundException e) {
                        Ui.toast(a, "На этом телефоне такой настройки нет");
                    }
                })
                .setNegativeButton("Не сейчас", null)
                .show();
    }

    // --- rename / move ---

    static void rename(Activity a, MediaItem m) {
        String name = m.name;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        EditText input = field(a, base);
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle("Переименовать")
                .setView(wrap(a, input))
                .setPositiveButton("Готово", (di, w) -> {
                    String next = input.getText().toString().trim();
                    if (next.isEmpty() || (next + ext).equals(name)) return;
                    if (next.contains("/")) {
                        Ui.toast(a, "Нельзя использовать «/» в имени");
                        return;
                    }
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, next + ext);
                    write(a, Collections.singletonList(m), Collections.singletonList(v));
                })
                .setNegativeButton("Отмена", null)
                .create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
    }

    static void move(Activity a, List<MediaItem> items) {
        if (items.isEmpty()) return;
        Context app = a.getApplicationContext();
        io.execute(() -> {
            List<Album> albums = MediaRepo.albums(MediaRepo.load(app, false));
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                List<String> paths = new ArrayList<>();
                List<CharSequence> labels = new ArrayList<>();
                labels.add("＋ Новый альбом…");
                paths.add(null);
                for (Album al : albums) {
                    if (al.relPath == null || al.relPath.isEmpty() || al.relPath.startsWith("Android/")) continue;
                    labels.add(al.name + "  ·  " + Ui.count(al.count));
                    paths.add(al.relPath);
                }
                new AlertDialog.Builder(a)
                        .setTitle(items.size() == 1 ? "Переместить в альбом" : "Переместить " + items.size() + " шт. в альбом")
                        .setItems(labels.toArray(new CharSequence[0]), (d, which) -> {
                            if (which == 0) askNewAlbum(a, items);
                            else moveTo(a, items, paths.get(which));
                        })
                        .setNegativeButton("Отмена", null)
                        .show();
            });
        });
    }

    private static void askNewAlbum(Activity a, List<MediaItem> items) {
        EditText input = field(a, "");
        input.setHint("Название альбома");
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle("Новый альбом")
                .setView(wrap(a, input))
                .setPositiveButton("Создать", (di, w) -> {
                    String name = input.getText().toString().trim().replace("/", " ");
                    if (name.isEmpty()) return;
                    moveTo(a, items, Environment.DIRECTORY_PICTURES + "/" + name + "/");
                })
                .setNegativeButton("Отмена", null)
                .create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
    }

    private static void moveTo(Activity a, List<MediaItem> items, String relPath) {
        List<MediaItem> todo = new ArrayList<>();
        List<ContentValues> values = new ArrayList<>();
        for (MediaItem m : items) {
            if (relPath.equalsIgnoreCase(m.relPath)) continue;
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
            todo.add(m);
            values.add(v);
        }
        if (todo.isEmpty()) {
            Ui.toast(a, "Уже в этом альбоме");
            return;
        }
        write(a, todo, values);
    }

    // --- intents to other apps ---

    static void share(Activity a, List<MediaItem> items) {
        if (items.isEmpty()) return;
        Intent i;
        if (items.size() == 1) {
            i = new Intent(Intent.ACTION_SEND).setType(mime(items.get(0)))
                    .putExtra(Intent.EXTRA_STREAM, items.get(0).uri);
        } else {
            boolean anyVideo = false, anyPhoto = false;
            for (MediaItem m : items) {
                if (m.video) anyVideo = true;
                else anyPhoto = true;
            }
            i = new Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType(anyVideo && anyPhoto ? "*/*" : anyVideo ? "video/*" : "image/*")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris(items));
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        launch(a, Intent.createChooser(i, null));
    }

    /**
     * The editor needs write access, and we can only pass on what we hold ourselves: for photos
     * from MediaStore, ask Android for write access first (no dialog with "media management").
     */
    static void edit(Activity a, MediaItem m) {
        if (m.inStore()) {
            request(a, Collections.singletonList(m),
                    MediaStore.createWriteRequest(a.getContentResolver(), Collections.singletonList(m.uri)), RC_EDIT);
        } else {
            launchEditor(a, m, false);
        }
    }

    private static void launchEditor(Activity a, MediaItem m, boolean canWrite) {
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | (canWrite ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
        Intent i = new Intent(Intent.ACTION_EDIT).setDataAndType(m.uri, mime(m)).addFlags(flags);
        launch(a, Intent.createChooser(i, "Изменить в"));
    }

    /** Never let another app's absence or a refused grant crash the gallery. */
    private static void launch(Activity a, Intent i) {
        try {
            a.startActivity(i);
        } catch (ActivityNotFoundException e) {
            Ui.toast(a, "Нет подходящего приложения");
        } catch (SecurityException e) {
            Log.w(TAG, "launch refused", e);
            Ui.toast(a, "Android не разрешил передать файл");
        }
    }

    static void setAs(Activity a, MediaItem m) {
        Intent i = new Intent(Intent.ACTION_ATTACH_DATA).setDataAndType(m.uri, mime(m))
                .putExtra("mimeType", mime(m))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        launch(a, Intent.createChooser(i, "Установить как"));
    }

    static void openWith(Activity a, MediaItem m) {
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(m.uri, mime(m))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        launch(a, Intent.createChooser(i, "Открыть в"));
    }

    // --- details ---

    static void showInfo(Activity a, MediaItem m) {
        Context app = a.getApplicationContext();
        io.execute(() -> {
            List<String[]> rows = new ArrayList<>();
            rows.add(new String[]{"Имя", m.name});
            if (m.date > 0) rows.add(new String[]{"Дата", Ui.fullDate(m.date)});
            if (m.width > 0 && m.height > 0) {
                String mp = String.format(Ui.RU, "%.1f Мп", m.width * (double) m.height / 1e6);
                rows.add(new String[]{"Разрешение", m.width + " × " + m.height + (m.video ? "" : "  ·  " + mp)});
            }
            if (m.size > 0) rows.add(new String[]{"Размер", Ui.size(m.size)});
            if (m.video && m.duration > 0) rows.add(new String[]{"Длительность", Ui.duration(m.duration)});
            double[] latLong = null;
            if (!m.video) {
                try (InputStream in = openOriginal(app, m)) {
                    ExifInterface ex = new ExifInterface(in);
                    String camera = camera(ex.getAttribute(ExifInterface.TAG_MAKE), ex.getAttribute(ExifInterface.TAG_MODEL));
                    if (camera != null) rows.add(new String[]{"Камера", camera});
                    List<String> shot = new ArrayList<>();
                    double f = ex.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0);
                    if (f > 0) shot.add(String.format(Ui.RU, "f/%.1f", f));
                    double t = ex.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0);
                    if (t > 0) shot.add(t < 1 ? "1/" + Math.round(1 / t) + " с" : String.format(Ui.RU, "%.1f с", t));
                    String iso = ex.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS);
                    if (iso != null) shot.add("ISO " + iso);
                    double fl = ex.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0);
                    if (fl > 0) shot.add(String.format(Ui.RU, "%.1f мм", fl));
                    if (!shot.isEmpty()) rows.add(new String[]{"Съёмка", String.join("  ·  ", shot)});
                    float[] ll = new float[2];
                    if (ex.getLatLong(ll)) latLong = new double[]{ll[0], ll[1]};
                    if (latLong != null) {
                        rows.add(new String[]{"Место", String.format(Locale.US, "%.5f, %.5f", latLong[0], latLong[1])});
                    }
                } catch (Exception e) {
                    // No EXIF (PNG, screenshot, …) is normal.
                }
            }
            if (m.path != null) rows.add(new String[]{"Путь", m.path});
            if (!m.mime.isEmpty()) rows.add(new String[]{"Тип", m.mime});
            double[] where = latLong;
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                AlertDialog.Builder b = new AlertDialog.Builder(a)
                        .setTitle("Сведения")
                        .setView(infoView(a, rows))
                        .setPositiveButton("Закрыть", null);
                if (where != null) {
                    b.setNeutralButton("На карте", (d, w) -> {
                        String ll = String.format(Locale.US, "%.6f,%.6f", where[0], where[1]);
                        try {
                            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + ll + "?q=" + ll)));
                        } catch (ActivityNotFoundException e) {
                            Ui.toast(a, "Нет приложения с картами");
                        }
                    });
                }
                b.show();
            });
        });
    }

    private static String camera(String make, String model) {
        if (model == null || model.trim().isEmpty()) return make;
        if (make == null || model.toLowerCase(Locale.ROOT).startsWith(make.toLowerCase(Locale.ROOT))) return model.trim();
        return make.trim() + " " + model.trim();
    }

    /** With ACCESS_MEDIA_LOCATION the original keeps its GPS tags; otherwise Android strips them. */
    private static InputStream openOriginal(Context c, MediaItem m) throws IOException {
        ContentResolver cr = c.getContentResolver();
        if (m.inStore() && c.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                InputStream in = cr.openInputStream(MediaStore.setRequireOriginal(m.uri));
                if (in != null) return in;
            } catch (Exception ignored) {
                // fall back to the redacted stream
            }
        }
        try {
            InputStream in = cr.openInputStream(m.uri);
            if (in != null) return in;
        } catch (Exception e) {
            if (m.path == null) throw new IOException(e);
        }
        if (m.path != null) return new FileInputStream(m.path);
        throw new IOException("cannot open " + m.uri);
    }

    private static ScrollView infoView(Context c, List<String[]> rows) {
        LinearLayout list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(c, 24);
        list.setPadding(p, Ui.dp(c, 8), p, 0);
        for (String[] r : rows) {
            TextView label = new TextView(c);
            label.setText(r[0]);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            label.setAlpha(0.6f);
            list.addView(label);
            TextView value = new TextView(c);
            value.setText(r[1]);
            value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            value.setTextIsSelectable(true);
            value.setPadding(0, 0, 0, Ui.dp(c, 12));
            list.addView(value);
        }
        ScrollView sv = new ScrollView(c);
        sv.addView(list);
        return sv;
    }

    private static EditText field(Context c, String text) {
        EditText e = new EditText(c);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setText(text);
        e.setSelectAllOnFocus(true);
        return e;
    }

    private static FrameLayout wrap(Context c, EditText e) {
        FrameLayout f = new FrameLayout(c);
        int p = Ui.dp(c, 20);
        f.setPadding(p, Ui.dp(c, 8), p, 0);
        f.addView(e);
        return f;
    }

    // --- helpers ---

    private static ArrayList<Uri> uris(List<MediaItem> items) {
        ArrayList<Uri> out = new ArrayList<>(items.size());
        for (MediaItem m : items) out.add(m.uri);
        return out;
    }

    private static String mime(MediaItem m) {
        return !m.mime.isEmpty() ? m.mime : m.video ? "video/*" : "image/*";
    }
}
