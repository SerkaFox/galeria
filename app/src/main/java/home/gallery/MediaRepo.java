package home.gallery;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.MediaStore.Files.FileColumns;
import android.provider.MediaStore.MediaColumns;
import android.provider.OpenableColumns;
import android.util.Log;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Reads photos and videos straight from MediaStore. No own database, no copies. */
final class MediaRepo {
    private static final String TAG = "MediaRepo";

    static final Uri FILES = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
    private static final Uri IMAGES = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
    private static final Uri VIDEOS = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);

    private static final String[] PROJECTION = {
            MediaColumns._ID,
            MediaColumns.DISPLAY_NAME,
            MediaColumns.MIME_TYPE,
            MediaColumns.BUCKET_ID,
            MediaColumns.BUCKET_DISPLAY_NAME,
            MediaColumns.RELATIVE_PATH,
            MediaColumns.DATA,
            MediaColumns.DATE_TAKEN,
            MediaColumns.DATE_MODIFIED,
            MediaColumns.SIZE,
            MediaColumns.WIDTH,
            MediaColumns.HEIGHT,
            MediaColumns.ORIENTATION,
            MediaColumns.DURATION,
            MediaColumns.IS_FAVORITE,
            MediaColumns.DATE_EXPIRES,
    };

    private MediaRepo() {
    }

    /** All photos and videos, newest first. trashed = only what is in the trash. */
    static List<MediaItem> load(Context c, boolean trashed) {
        Bundle args = new Bundle();
        args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, FileColumns.MEDIA_TYPE + " IN ("
                + FileColumns.MEDIA_TYPE_IMAGE + "," + FileColumns.MEDIA_TYPE_VIDEO + ")");
        args.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaColumns.DATE_MODIFIED + " DESC");
        args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, trashed ? MediaStore.MATCH_ONLY : MediaStore.MATCH_EXCLUDE);
        List<MediaItem> out = new ArrayList<>();
        try (Cursor cur = c.getContentResolver().query(FILES, PROJECTION, args, null)) {
            if (cur != null) {
                Columns k = new Columns(cur);
                while (cur.moveToNext()) out.add(read(cur, k, null));
            }
        } catch (Exception e) {
            Log.w(TAG, "load failed", e);
        }
        out.sort((a, b) -> Long.compare(b.date, a.date));
        return out;
    }

    /** Resolves a uri handed to us by another app. Falls back to a bare item for non-MediaStore uris. */
    static MediaItem single(Context c, Uri uri, String typeHint) {
        ContentResolver cr = c.getContentResolver();
        if (MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            try (Cursor cur = cr.query(uri, PROJECTION, null, null, null)) {
                if (cur != null && cur.moveToFirst()) return read(cur, new Columns(cur), uri);
            } catch (Exception e) {
                Log.w(TAG, "single failed for " + uri, e);
            }
        }
        MediaItem m = new MediaItem();
        m.uri = uri;
        String mime = typeHint != null ? typeHint : cr.getType(uri);
        m.mime = mime != null ? mime : "";
        m.video = m.mime.startsWith("video/");
        if ("file".equals(uri.getScheme())) {
            m.path = uri.getPath();
            m.name = uri.getLastPathSegment();
            return m;
        }
        try (Cursor cur = cr.query(uri, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int n = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int s = cur.getColumnIndex(OpenableColumns.SIZE);
                if (n >= 0 && !cur.isNull(n)) m.name = cur.getString(n);
                if (s >= 0 && !cur.isNull(s)) m.size = cur.getLong(s);
            }
        } catch (Exception ignored) {
            // Some providers refuse queries; the image can still be opened.
        }
        if (m.name.isEmpty() && uri.getLastPathSegment() != null) m.name = uri.getLastPathSegment();
        return m;
    }

    /** Groups media by folder. Camera first, the rest by most recent activity. */
    static List<Album> albums(List<MediaItem> all) {
        LinkedHashMap<String, Album> map = new LinkedHashMap<>();
        for (MediaItem m : all) {
            Album a = map.get(m.bucketId);
            if (a == null) {
                a = new Album(m.bucketId, m.bucket.isEmpty() ? "Без названия" : m.bucket, m.relPath);
                a.cover = m;
                map.put(m.bucketId, a);
            }
            a.count++;
        }
        List<Album> list = new ArrayList<>(map.values());
        list.sort((x, y) -> Boolean.compare(y.isCamera(), x.isCamera()));
        // Same folder name in two places (e.g. two "Telegram"): show where each one lives.
        java.util.Map<String, Integer> names = new java.util.HashMap<>();
        for (Album a : list) names.merge(a.name, 1, Integer::sum);
        for (Album a : list) a.showPath = names.get(a.name) > 1;
        return list;
    }

    private static MediaItem read(Cursor cur, Columns k, Uri known) {
        MediaItem m = new MediaItem();
        m.id = cur.getLong(k.id);
        m.mime = str(cur, k.mime);
        m.video = m.mime.startsWith("video/");
        m.uri = known != null ? known : ContentUris.withAppendedId(m.video ? VIDEOS : IMAGES, m.id);
        m.name = str(cur, k.name);
        m.bucketId = str(cur, k.bucketId);
        m.bucket = str(cur, k.bucket);
        m.relPath = str(cur, k.relPath);
        String path = str(cur, k.data);
        m.path = path.isEmpty() ? null : path;
        long taken = num(cur, k.taken);
        m.modified = num(cur, k.modified);
        m.date = taken > 0 ? taken : m.modified * 1000;
        m.size = num(cur, k.size);
        int w = (int) num(cur, k.width), h = (int) num(cur, k.height);
        long orientation = num(cur, k.orientation);
        boolean swap = orientation == 90 || orientation == 270;
        m.width = swap ? h : w;
        m.height = swap ? w : h;
        m.duration = num(cur, k.duration);
        m.favorite = num(cur, k.favorite) == 1;
        m.expires = num(cur, k.expires);
        return m;
    }

    private static String str(Cursor c, int i) {
        if (i < 0 || c.isNull(i)) return "";
        String s = c.getString(i);
        return s != null ? s : "";
    }

    private static long num(Cursor c, int i) {
        return i < 0 || c.isNull(i) ? 0 : c.getLong(i);
    }

    private static final class Columns {
        final int id, name, mime, bucketId, bucket, relPath, data, taken, modified, size,
                width, height, orientation, duration, favorite, expires;

        Columns(Cursor c) {
            id = c.getColumnIndex(MediaColumns._ID);
            name = c.getColumnIndex(MediaColumns.DISPLAY_NAME);
            mime = c.getColumnIndex(MediaColumns.MIME_TYPE);
            bucketId = c.getColumnIndex(MediaColumns.BUCKET_ID);
            bucket = c.getColumnIndex(MediaColumns.BUCKET_DISPLAY_NAME);
            relPath = c.getColumnIndex(MediaColumns.RELATIVE_PATH);
            data = c.getColumnIndex(MediaColumns.DATA);
            taken = c.getColumnIndex(MediaColumns.DATE_TAKEN);
            modified = c.getColumnIndex(MediaColumns.DATE_MODIFIED);
            size = c.getColumnIndex(MediaColumns.SIZE);
            width = c.getColumnIndex(MediaColumns.WIDTH);
            height = c.getColumnIndex(MediaColumns.HEIGHT);
            orientation = c.getColumnIndex(MediaColumns.ORIENTATION);
            duration = c.getColumnIndex(MediaColumns.DURATION);
            favorite = c.getColumnIndex(MediaColumns.IS_FAVORITE);
            expires = c.getColumnIndex(MediaColumns.DATE_EXPIRES);
        }
    }
}
