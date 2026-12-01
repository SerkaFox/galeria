package home.gallery;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Recently opened PDFs. Android won't let a gallery list every PDF on the phone, so we remember them. */
final class PdfRecents {
    static final class Entry {
        final Uri uri;
        final String name;
        final long time;

        Entry(Uri uri, String name, long time) {
            this.uri = uri;
            this.name = name;
            this.time = time;
        }
    }

    private static final int MAX = 40;

    private PdfRecents() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("pdf", Context.MODE_PRIVATE);
    }

    static List<Entry> list(Context c) {
        List<Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("recents", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Entry(Uri.parse(o.getString("uri")), o.optString("name"), o.optLong("time")));
            }
        } catch (Exception ignored) {
            // corrupt list: start over
        }
        return out;
    }

    static void add(Context c, Uri uri, String name) {
        List<Entry> list = list(c);
        list.removeIf(e -> e.uri.equals(uri));
        list.add(0, new Entry(uri, name, System.currentTimeMillis()));
        save(c, list);
    }

    /** Adds only uris we can open again later: our own MediaStore files or ones with a persisted grant. */
    static void addIfReopenable(Context c, Uri uri, String name) {
        boolean ours = android.provider.MediaStore.AUTHORITY.equals(uri.getAuthority());
        boolean persisted = false;
        for (android.content.UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
            if (p.getUri().equals(uri)) persisted = true;
        }
        if (ours || persisted || "file".equals(uri.getScheme())) add(c, uri, name);
    }

    static void remove(Context c, Uri uri) {
        List<Entry> list = list(c);
        list.removeIf(e -> e.uri.equals(uri));
        save(c, list);
    }

    private static void save(Context c, List<Entry> list) {
        JSONArray a = new JSONArray();
        try {
            for (int i = 0; i < list.size() && i < MAX; i++) {
                Entry e = list.get(i);
                a.put(new JSONObject().put("uri", e.uri.toString()).put("name", e.name).put("time", e.time));
            }
        } catch (Exception ignored) {
            // JSONObject.put only throws for NaN numbers
        }
        prefs(c).edit().putString("recents", a.toString()).apply();
    }
}
