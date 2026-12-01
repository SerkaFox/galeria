package home.gallery;

/** A folder of media, or one of the virtual entries (all videos, trash). */
final class Album {
    static final String VIDEOS = "__videos__";
    static final String TRASH = "__trash__";

    final String id, name, relPath;
    MediaItem cover;
    int count;
    int icon;
    boolean showPath;

    Album(String id, String name, String relPath) {
        this.id = id;
        this.name = name;
        this.relPath = relPath;
    }

    boolean isCamera() {
        return relPath != null && relPath.equalsIgnoreCase("DCIM/Camera/");
    }

    boolean isVirtual() {
        return VIDEOS.equals(id) || TRASH.equals(id);
    }
}
