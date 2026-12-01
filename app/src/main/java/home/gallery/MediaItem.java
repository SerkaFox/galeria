package home.gallery;

import android.net.Uri;

import java.util.Locale;

/** One photo or video. id < 0 means it did not come from MediaStore (e.g. another app's file). */
final class MediaItem {
    long id = -1;
    Uri uri;
    boolean video;
    String name = "";
    String mime = "";
    String bucketId = "";
    String bucket = "";
    String relPath = "";
    String path;
    long date;        // ms, taken date or modification date
    long modified;    // s
    long size;
    int width, height;
    long duration;    // ms
    long expires;     // s, only for trashed items
    boolean favorite;

    private String searchText;

    boolean inStore() {
        return id >= 0;
    }

    String searchText() {
        if (searchText == null) {
            searchText = (name + " " + bucket + " " + Ui.monthTitle(date)).toLowerCase(Locale.ROOT);
        }
        return searchText;
    }

    void copyFrom(MediaItem o) {
        name = o.name;
        bucketId = o.bucketId;
        bucket = o.bucket;
        relPath = o.relPath;
        path = o.path;
        modified = o.modified;
        favorite = o.favorite;
        searchText = null;
    }
}
