package home.gallery;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements GridAdapter.Listener {
    private enum Screen {PHOTOS, ALBUMS, FAVORITES, ALBUM, VIDEOS, TRASH, DOCS}

    private static final int RC_PERMISSION = 1, RC_OPEN_PDF = 2;
    private static final int TYPE_ALL = 0, TYPE_PHOTO = 1, TYPE_VIDEO = 2;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable reloadTask = this::reload;
    private SharedPreferences prefs;
    private ContentObserver observer;

    private List<MediaItem> all = new ArrayList<>();
    private List<MediaItem> trash = new ArrayList<>();
    private List<Album> albums = new ArrayList<>();
    private List<MediaItem> shown = new ArrayList<>();
    private boolean loaded;

    private Screen screen = Screen.PHOTOS, trashReturn = Screen.PHOTOS;
    private Album album;
    private int typeFilter, columns;
    private boolean oldestFirst, searching;
    private String query = "";
    private boolean pickMode, pickMultiple;
    private Parcelable photosScroll;

    private RecyclerView grid, albumList;
    private GridLayoutManager gridLayout, albumLayout;
    private GridAdapter adapter;
    private AlbumAdapter albumAdapter;
    private GridTouch gridTouch;
    private FastScroller scroller;
    private View normalBar, searchBar, selectBar, permissionView, bottomNav;
    private View emptyView;
    private ImageView emptyImage;
    private TextView title, subtitle, emptyText, selectCount;
    private ImageButton backButton, searchButton, moreButton;
    private EditText searchInput;
    private LinearLayout selectActions;
    private final View[] tabs = new View[4];
    private View docsView;
    private DocsAdapter docsAdapter;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences("gallery", MODE_PRIVATE);
        columns = prefs.getInt("columns", 4);
        typeFilter = prefs.getInt("type", TYPE_ALL);
        oldestFirst = prefs.getBoolean("oldest", false);

        Intent in = getIntent();
        String action = in.getAction();
        pickMode = Intent.ACTION_PICK.equals(action) || Intent.ACTION_GET_CONTENT.equals(action);
        if (pickMode) {
            pickMultiple = in.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
            String type = in.resolveType(this);
            if (type == null) typeFilter = TYPE_ALL;
            else if (type.contains("image")) typeFilter = TYPE_PHOTO;
            else if (type.contains("video")) typeFilter = TYPE_VIDEO;
            else typeFilter = TYPE_ALL;
        }

        bindViews();
        setupGrid();
        setupAlbums();
        setupBars();
        setupNav();

        if (hasPermission()) {
            start();
        } else {
            showPermission();
            if (!prefs.getBoolean("asked", false)) requestPermission();
        }
    }

    private void bindViews() {
        grid = findViewById(R.id.grid);
        albumList = findViewById(R.id.albums);
        scroller = findViewById(R.id.fast_scroller);
        normalBar = findViewById(R.id.normal_bar);
        searchBar = findViewById(R.id.search_bar);
        selectBar = findViewById(R.id.select_bar);
        permissionView = findViewById(R.id.permission);
        bottomNav = findViewById(R.id.bottom_nav);
        title = findViewById(R.id.title);
        subtitle = findViewById(R.id.subtitle);
        emptyView = findViewById(R.id.empty);
        emptyImage = findViewById(R.id.empty_image);
        emptyText = findViewById(R.id.empty_text);
        selectCount = findViewById(R.id.select_count);
        backButton = findViewById(R.id.back);
        searchButton = findViewById(R.id.search);
        moreButton = findViewById(R.id.more);
        searchInput = findViewById(R.id.search_input);
        selectActions = findViewById(R.id.select_actions);
    }

    private void setupGrid() {
        adapter = new GridAdapter(this, this);
        gridLayout = new GridLayoutManager(this, span());
        gridLayout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int pos) {
                return adapter.isHeader(pos) ? gridLayout.getSpanCount() : 1;
            }
        });
        grid.setLayoutManager(gridLayout);
        grid.setAdapter(adapter);
        grid.setItemAnimator(null);
        grid.setHasFixedSize(true);
        grid.setItemViewCacheSize(40);
        gridTouch = new GridTouch(grid, adapter, zoomIn -> setColumns(columns + (zoomIn ? -1 : 1)));
        grid.addOnItemTouchListener(gridTouch);
        scroller.attach(grid, pos -> {
            MediaItem m = adapter.itemAtOrAfter(pos);
            return m == null ? null : Ui.monthTitle(m.date);
        });
        updateThumbSize();
    }

    private void setupAlbums() {
        albumAdapter = new AlbumAdapter(this, this::openAlbum);
        albumLayout = new GridLayoutManager(this, albumSpan());
        albumList.setLayoutManager(albumLayout);
        albumList.setAdapter(albumAdapter);
    }

    private void setupBars() {
        backButton.setOnClickListener(v -> onBackPressed());
        searchButton.setOnClickListener(v -> openSearch());
        moreButton.setOnClickListener(v -> showMenu());
        findViewById(R.id.search_close).setOnClickListener(v -> closeSearch());
        findViewById(R.id.select_close).setOnClickListener(v -> exitSelection());
        findViewById(R.id.permission_button).setOnClickListener(v -> requestPermission());
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s.toString().trim().toLowerCase(Locale.ROOT);
                if (q.equals(query)) return;
                query = q;
                refresh();
                gridLayout.scrollToPosition(0);
            }
        });
    }

    private void setupNav() {
        LinearLayout nav = (LinearLayout) bottomNav;
        tabs[0] = addTab(nav, R.drawable.ic_photo, "Фото", () -> setScreen(Screen.PHOTOS));
        tabs[1] = addTab(nav, R.drawable.ic_albums, "Альбомы", () -> setScreen(Screen.ALBUMS));
        tabs[2] = addTab(nav, R.drawable.ic_favorite_border, "Избранное", () -> setScreen(Screen.FAVORITES));
        tabs[3] = addTab(nav, R.drawable.ic_file, "Файлы", () -> setScreen(Screen.DOCS));
        if (pickMode) tabs[3].setVisibility(View.GONE);

        docsView = findViewById(R.id.docs);
        RecyclerView docsList = findViewById(R.id.docs_list);
        docsList.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(this));
        docsAdapter = new DocsAdapter(this, new DocsAdapter.Listener() {
            @Override
            public void onOpen(PdfRecents.Entry e) {
                openDocument(e.uri, e.name);
            }

            @Override
            public void onLongPress(PdfRecents.Entry e) {
                new android.app.AlertDialog.Builder(MainActivity.this)
                        .setMessage("Убрать «" + e.name + "» из списка? Сам файл останется на месте.")
                        .setPositiveButton("Убрать", (d, w) -> {
                            PdfRecents.remove(MainActivity.this, e.uri);
                            refresh();
                        })
                        .setNegativeButton("Отмена", null)
                        .show();
            }
        });
        docsList.setAdapter(docsAdapter);
        findViewById(R.id.open_pdf).setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "application/zip", "application/x-zip-compressed",
                            "application/x-rar-compressed", "application/vnd.rar", "application/x-rar", "application/rar",
                            "application/x-7z-compressed", "application/octet-stream", "text/plain", "text/markdown", "text/x-markdown"});
            startActivityForResult(i, RC_OPEN_PDF);
        });
    }

    private View addTab(LinearLayout nav, int icon, String label, Runnable click) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        t.setBackgroundResource(tv.resourceId);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setImageTintList(getColorStateList(R.color.nav_tint));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackgroundResource(R.drawable.nav_pill);
        t.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 32)));
        TextView tx = new TextView(this);
        tx.setText(label);
        tx.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tx.setTextColor(getColorStateList(R.color.nav_text));
        tx.setPadding(0, Ui.dp(this, 4), 0, 0);
        tx.setGravity(Gravity.CENTER);
        tx.setSingleLine(true);
        t.addView(tx, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        t.setOnClickListener(v -> click.run());
        nav.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return t;
    }

    // --- permission & loading ---

    private String readPermission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasPermission() {
        return checkSelfPermission(readPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestPermission() {
        if (prefs.getBoolean("asked", false) && !shouldShowRequestPermissionRationale(readPermission())) {
            // Denied for good: only the settings screen can help now.
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
            return;
        }
        prefs.edit().putBoolean("asked", true).apply();
        List<String> p = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            p.add(Manifest.permission.READ_MEDIA_IMAGES);
            p.add(Manifest.permission.READ_MEDIA_VIDEO);
        } else {
            p.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        p.add(Manifest.permission.ACCESS_MEDIA_LOCATION);
        requestPermissions(p.toArray(new String[0]), RC_PERMISSION);
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] permissions, int[] results) {
        if (rc != RC_PERMISSION) return;
        if (hasPermission()) start();
        else showPermission();
    }

    private void showPermission() {
        permissionView.setVisibility(View.VISIBLE);
    }

    private void start() {
        permissionView.setVisibility(View.GONE);
        if (observer == null) {
            observer = new ContentObserver(main) {
                @Override
                public void onChange(boolean selfChange) {
                    main.removeCallbacks(reloadTask);
                    main.postDelayed(reloadTask, 400);
                }
            };
            getContentResolver().registerContentObserver(MediaStore.AUTHORITY_URI, true, observer);
        }
        reload();
    }

    private void reload() {
        boolean needTrash = screen == Screen.TRASH;
        io.execute(() -> {
            List<MediaItem> a = MediaRepo.load(this, false);
            List<MediaItem> t = needTrash ? MediaRepo.load(this, true) : null;
            List<Album> al = MediaRepo.albums(a);
            main.post(() -> {
                if (isDestroyed()) return;
                all = a;
                albums = al;
                if (t != null) trash = t;
                loaded = true;
                refresh();
            });
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!loaded && permissionView.getVisibility() == View.VISIBLE && hasPermission()) start();
        if (screen == Screen.DOCS) refresh();
        long id = ViewerActivity.lastViewedId;
        if (id >= 0) {
            ViewerActivity.lastViewedId = -1;
            int pos = adapter.positionOf(id);
            if (pos >= 0) {
                int first = gridLayout.findFirstCompletelyVisibleItemPosition();
                int last = gridLayout.findLastCompletelyVisibleItemPosition();
                if (pos < first || pos > last) gridLayout.scrollToPositionWithOffset(pos, grid.getHeight() / 3);
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (observer != null) getContentResolver().unregisterContentObserver(observer);
        main.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    // --- rendering ---

    private int span() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        return landscape ? Math.round(columns * 1.75f) : columns;
    }

    private int albumSpan() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE ? 5 : 3;
    }

    private void updateThumbSize() {
        int cell = getResources().getDisplayMetrics().widthPixels / span();
        adapter.thumbSize = cell > 420 ? 512 : cell > 260 ? 384 : 256;
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        gridLayout.setSpanCount(span());
        albumLayout.setSpanCount(albumSpan());
        updateThumbSize();
        refresh();
    }

    private void refresh() {
        if (!loaded) {
            updateTopBar();
            updateNav();
            return;
        }
        boolean albumsScreen = screen == Screen.ALBUMS, docsScreen = screen == Screen.DOCS;
        grid.setVisibility(albumsScreen || docsScreen ? View.GONE : View.VISIBLE);
        scroller.setVisibility(albumsScreen || docsScreen ? View.GONE : View.VISIBLE);
        albumList.setVisibility(albumsScreen ? View.VISIBLE : View.GONE);
        docsView.setVisibility(docsScreen ? View.VISIBLE : View.GONE);
        if (docsScreen) {
            List<PdfRecents.Entry> docs = PdfRecents.list(this);
            docsAdapter.setData(docs);
            emptyText.setText("Здесь появятся PDF, тексты (txt, md) и архивы (ZIP, RAR, 7z), которые вы открывали.\nPDF можно и собрать из фото: выделите их, нажмите «Ещё» → «Создать PDF».");
            emptyImage.setVisibility(View.GONE);
            emptyView.setVisibility(docs.isEmpty() ? View.VISIBLE : View.GONE);
        } else if (albumsScreen) {
            albumAdapter.setData(albumsWithExtras());
            emptyView.setVisibility(View.GONE);
        } else {
            shown = filtered();
            adapter.setData(shown, columns <= 4);
            emptyText.setText(emptyText());
            emptyImage.setImageResource(screen == Screen.TRASH ? R.drawable.art_empty_trash
                    : screen == Screen.FAVORITES ? R.drawable.art_empty_favorites : R.drawable.art_empty_photos);
            emptyImage.setVisibility(query.isEmpty() ? View.VISIBLE : View.GONE);
            emptyView.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        }
        updateTopBar();
        updateNav();
    }

    private List<Album> albumsWithExtras() {
        List<Album> list = new ArrayList<>(albums);
        Album videos = new Album(Album.VIDEOS, "Видео", null);
        videos.icon = R.drawable.ic_play_circle;
        for (MediaItem m : all) {
            if (!m.video) continue;
            if (videos.cover == null) videos.cover = m;
            videos.count++;
        }
        if (videos.count > 0) list.add(Math.min(1, list.size()), videos);
        if (!pickMode) {
            Album bin = new Album(Album.TRASH, "Корзина", null);
            bin.icon = R.drawable.ic_delete;
            bin.count = -1;
            list.add(bin);
        }
        return list;
    }

    private List<MediaItem> filtered() {
        List<MediaItem> src;
        switch (screen) {
            case TRASH:
                src = trash;
                break;
            default:
                src = all;
        }
        boolean typeApplies = screen == Screen.PHOTOS || screen == Screen.FAVORITES || screen == Screen.ALBUM;
        List<MediaItem> out = new ArrayList<>(src.size());
        for (MediaItem m : src) {
            if (screen == Screen.FAVORITES && !m.favorite) continue;
            if (screen == Screen.ALBUM && album != null && !album.id.equals(m.bucketId)) continue;
            if (screen == Screen.VIDEOS && !m.video) continue;
            if (typeApplies && typeFilter == TYPE_PHOTO && m.video) continue;
            if (typeApplies && typeFilter == TYPE_VIDEO && !m.video) continue;
            if (!query.isEmpty() && !m.searchText().contains(query)) continue;
            out.add(m);
        }
        if (oldestFirst) Collections.reverse(out);
        return out;
    }

    private String emptyText() {
        if (!query.isEmpty()) return "Ничего не нашлось";
        switch (screen) {
            case FAVORITES:
                return "Здесь пока пусто.\nНажмите ♡ на фото, чтобы добавить его в избранное.";
            case TRASH:
                return "Корзина пуста.\nУдалённые файлы хранятся здесь 30 дней.";
            default:
                return "Здесь пока нет фото и видео";
        }
    }

    private String titleText() {
        switch (screen) {
            case ALBUMS:
                return "Альбомы";
            case FAVORITES:
                return "Избранное";
            case ALBUM:
                return album != null ? album.name : "";
            case VIDEOS:
                return "Видео";
            case TRASH:
                return "Корзина";
            case DOCS:
                return "Файлы";
            default:
                return pickMode ? (pickMultiple ? "Выберите файлы" : "Выберите файл") : "Галерея";
        }
    }

    private String subtitleText() {
        if (!loaded) return "Загрузка…";
        if (screen == Screen.ALBUMS) return Ui.count(albums.size()) + " альбомов";
        if (screen == Screen.TRASH) return "Файлы удаляются навсегда через 30 дней";
        if (screen == Screen.DOCS) return "PDF, txt, md и архивы ZIP, RAR, 7z";
        int photos = 0, videos = 0;
        for (MediaItem m : shown) {
            if (m.video) videos++;
            else photos++;
        }
        if (videos == 0) return Ui.count(photos) + " фото";
        if (photos == 0) return Ui.count(videos) + " видео";
        return Ui.count(photos) + " фото  ·  " + Ui.count(videos) + " видео";
    }

    private void updateTopBar() {
        boolean selecting = adapter.isSelecting();
        selectBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        searchBar.setVisibility(!selecting && searching ? View.VISIBLE : View.GONE);
        normalBar.setVisibility(!selecting && !searching ? View.VISIBLE : View.GONE);
        boolean sub = screen == Screen.ALBUM || screen == Screen.VIDEOS || screen == Screen.TRASH;
        backButton.setVisibility(sub ? View.VISIBLE : View.GONE);
        title.setText(titleText());
        subtitle.setText(subtitleText());
        searchButton.setVisibility(screen != Screen.TRASH && screen != Screen.ALBUMS && screen != Screen.DOCS ? View.VISIBLE : View.GONE);
        moreButton.setVisibility(screen != Screen.DOCS ? View.VISIBLE : View.GONE);
        if (selecting) updateSelectBar();
    }

    private void updateNav() {
        Screen s = screen == Screen.TRASH ? trashReturn : screen;
        int sel = s == Screen.DOCS ? 3 : s == Screen.FAVORITES ? 2 : (s == Screen.ALBUMS || s == Screen.ALBUM || s == Screen.VIDEOS) ? 1 : 0;
        for (int i = 0; i < tabs.length; i++) tabs[i].setSelected(i == sel);
        bottomNav.setVisibility(adapter.isSelecting() ? View.GONE : View.VISIBLE);
    }

    // --- navigation ---

    private void setScreen(Screen s) {
        if (s == screen) {
            if (s == Screen.ALBUMS) albumList.scrollToPosition(0);
            else gridLayout.scrollToPosition(0);
            return;
        }
        if (screen == Screen.PHOTOS) photosScroll = gridLayout.onSaveInstanceState();
        exitSelection();
        hideSearch();
        if (s == Screen.TRASH) {
            trashReturn = screen;
            trash = new ArrayList<>();
        }
        screen = s;
        if (s == Screen.TRASH) reload();
        refresh();
        if (s == Screen.PHOTOS && photosScroll != null) gridLayout.onRestoreInstanceState(photosScroll);
        else if (s != Screen.ALBUMS) gridLayout.scrollToPosition(0);
    }

    private void openAlbum(Album a) {
        if (Album.TRASH.equals(a.id)) {
            setScreen(Screen.TRASH);
        } else if (Album.VIDEOS.equals(a.id)) {
            setScreen(Screen.VIDEOS);
        } else {
            album = a;
            setScreen(Screen.ALBUM);
        }
    }

    @Override
    public void onBackPressed() {
        if (adapter.isSelecting()) {
            exitSelection();
            return;
        }
        if (searching) {
            closeSearch();
            return;
        }
        switch (screen) {
            case ALBUM:
            case VIDEOS:
                setScreen(Screen.ALBUMS);
                return;
            case TRASH:
                setScreen(trashReturn);
                return;
            case ALBUMS:
            case FAVORITES:
            case DOCS:
                setScreen(Screen.PHOTOS);
                return;
            default:
                super.onBackPressed();
        }
    }

    // --- search ---

    private void openSearch() {
        searching = true;
        updateTopBar();
        searchInput.requestFocus();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideSearch() {
        searching = false;
        query = "";
        searchInput.setText("");
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
    }

    private void closeSearch() {
        hideSearch();
        refresh();
    }

    // --- menu ---

    private void showMenu() {
        PopupMenu pm = new PopupMenu(this, moreButton);
        Menu m = pm.getMenu();
        boolean gridScreen = screen != Screen.ALBUMS;
        if (gridScreen && screen != Screen.VIDEOS && screen != Screen.TRASH && !pickMode) {
            m.add(1, 1, 0, "Фото и видео");
            m.add(1, 2, 1, "Только фото");
            m.add(1, 3, 2, "Только видео");
            m.setGroupCheckable(1, true, true);
            m.findItem(typeFilter == TYPE_PHOTO ? 2 : typeFilter == TYPE_VIDEO ? 3 : 1).setChecked(true);
        }
        if (gridScreen) {
            m.add(2, 4, 3, "Сначала новые");
            m.add(2, 5, 4, "Сначала старые");
            m.setGroupCheckable(2, true, true);
            m.findItem(oldestFirst ? 5 : 4).setChecked(true);
            if (!shown.isEmpty()) m.add(3, 6, 5, "Выбрать");
        }
        if (!pickMode && screen != Screen.TRASH) m.add(3, 7, 6, "Корзина");
        if (!pickMode && Build.VERSION.SDK_INT >= 31 && !MediaActions.canSkipConfirmation(this)) {
            m.add(3, 8, 7, "Удалять без подтверждения…");
        }
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                case 2:
                case 3:
                    typeFilter = item.getItemId() == 2 ? TYPE_PHOTO : item.getItemId() == 3 ? TYPE_VIDEO : TYPE_ALL;
                    prefs.edit().putInt("type", typeFilter).apply();
                    refresh();
                    break;
                case 4:
                case 5:
                    oldestFirst = item.getItemId() == 5;
                    prefs.edit().putBoolean("oldest", oldestFirst).apply();
                    refresh();
                    gridLayout.scrollToPosition(0);
                    break;
                case 6:
                    enterSelection();
                    break;
                case 7:
                    setScreen(Screen.TRASH);
                    break;
                case 8:
                    MediaActions.askMediaManagement(this);
                    break;
            }
            return true;
        });
        pm.show();
    }

    private void setColumns(int n) {
        n = Math.max(2, Math.min(7, n));
        if (n == columns) return;
        MediaItem anchor = adapter.itemAtOrAfter(gridLayout.findFirstVisibleItemPosition());
        columns = n;
        prefs.edit().putInt("columns", n).apply();
        gridLayout.setSpanCount(span());
        updateThumbSize();
        refresh();
        if (anchor != null) {
            int pos = adapter.positionOf(anchor.id);
            if (pos >= 0) gridLayout.scrollToPositionWithOffset(pos, 0);
        }
    }

    // --- selection ---

    @Override
    public void onItemClick(int index, int position) {
        if (pickMode && pickMultiple) {
            enterSelection();
            adapter.toggle(position);
            return;
        }
        if (pickMode) {
            returnPick(Collections.singletonList(shown.get(index)));
            return;
        }
        ViewerActivity.open(this, shown, index, screen == Screen.TRASH);
    }

    @Override
    public void onItemLongClick(int position) {
        if (pickMode && !pickMultiple) {
            // Long press in single-pick mode: preview instead of selecting.
            MediaItem m = adapter.itemAt(position);
            if (m != null) ViewerActivity.open(this, Collections.singletonList(m), 0, false);
            return;
        }
        enterSelection();
        if (adapter.isHeader(position)) {
            adapter.toggleGroup(position);
            return;
        }
        gridTouch.startDrag(position, !adapter.isSelected(position));
    }

    @Override
    public void onSelectionChanged() {
        if (adapter.isSelecting() && adapter.selectedCount() == 0 && !pickMode) {
            exitSelection();
            return;
        }
        updateSelectBar();
    }

    private void enterSelection() {
        if (adapter.isSelecting()) return;
        adapter.setSelecting(true);
        updateTopBar();
        updateNav();
    }

    private void exitSelection() {
        if (!adapter.isSelecting()) return;
        adapter.setSelecting(false);
        updateTopBar();
        updateNav();
    }

    private void updateSelectBar() {
        int n = adapter.selectedCount();
        selectCount.setText(n == 0 ? "Выберите" : "Выбрано: " + Ui.count(n));
        selectActions.removeAllViews();
        if (pickMode) {
            addSelectAction(R.drawable.ic_check, "Готово", v -> {
                List<MediaItem> s = adapter.selectedItems();
                if (!s.isEmpty()) returnPick(s);
            });
            return;
        }
        addSelectAction(R.drawable.ic_select_all, "Выбрать всё", v -> adapter.selectAll());
        if (screen == Screen.TRASH) {
            addSelectAction(R.drawable.ic_restore, "Восстановить", v -> MediaActions.restore(this, adapter.selectedItems()));
            addSelectAction(R.drawable.ic_delete_forever, "Удалить навсегда", v -> MediaActions.deleteForever(this, adapter.selectedItems()));
            return;
        }
        addSelectAction(R.drawable.ic_share, "Поделиться", v -> MediaActions.share(this, adapter.selectedItems()));
        List<MediaItem> sel = adapter.selectedItems();
        boolean allFav = !sel.isEmpty();
        for (MediaItem m : sel) {
            if (!m.favorite) {
                allFav = false;
                break;
            }
        }
        boolean unfav = allFav;
        addSelectAction(unfav ? R.drawable.ic_favorite : R.drawable.ic_favorite_border,
                unfav ? "Убрать из избранного" : "В избранное",
                v -> MediaActions.favorite(this, adapter.selectedItems(), !unfav));
        addSelectAction(R.drawable.ic_delete, "Удалить", v -> MediaActions.trash(this, adapter.selectedItems()));
        addSelectAction(R.drawable.ic_more, "Ещё", v -> {
            PopupMenu pm = new PopupMenu(this, v);
            pm.getMenu().add(0, 1, 0, "Переместить в альбом");
            pm.getMenu().add(0, 2, 1, "Создать PDF");
            pm.setOnMenuItemClickListener(item -> {
                if (item.getItemId() == 1) MediaActions.move(this, adapter.selectedItems());
                else createPdf(adapter.selectedItems());
                return true;
            });
            pm.show();
        });
    }

    private void addSelectAction(int icon, String label, View.OnClickListener click) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(icon);
        b.setImageTintList(getColorStateList(R.color.nav_tint));
        b.setContentDescription(label);
        b.setTooltipText(label);
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        b.setBackgroundResource(tv.resourceId);
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setOnClickListener(click);
        int s = Ui.dp(this, 44);
        selectActions.addView(b, new LinearLayout.LayoutParams(s, s));
    }

    @Override
    protected void onActivityResult(int rc, int result, Intent data) {
        super.onActivityResult(rc, result, data);
        if (rc == RC_OPEN_PDF) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (SecurityException e) {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }
                openDocument(uri, MediaRepo.single(this, uri, null).name);
            }
            return;
        }
        List<MediaItem> done = MediaActions.onResult(this, rc, result, this::reload);
        if (done == null) return;
        exitSelection();
        if (rc == MediaActions.RC_FAVORITE || rc == MediaActions.RC_UNFAVORITE) refresh();
        reload();
    }

    /** PDFs go to the editor, everything else (zip, rar, 7z…) to the archive browser. */
    private void openDocument(Uri uri, String name) {
        String type = getContentResolver().getType(uri);
        boolean pdf = "application/pdf".equals(type) || (name != null && name.toLowerCase(Locale.ROOT).endsWith(".pdf"));
        if (pdf) openPdf(uri);
        else if (TextActivity.isText(name, type)) startActivity(new Intent(this, TextActivity.class).setData(uri));
        else startActivity(new Intent(this, ArchiveActivity.class).setData(uri));
    }

    private void openPdf(Uri uri) {
        // Same app: our own persisted grant covers it, and re-granting a lost grant would crash.
        startActivity(new Intent(this, PdfActivity.class).setData(uri));
    }

    private void createPdf(List<MediaItem> items) {
        List<MediaItem> photos = new ArrayList<>();
        for (MediaItem m : items) if (!m.video) photos.add(m);
        if (photos.isEmpty()) {
            Ui.toast(this, "Выберите фото — видео в PDF не добавить");
            return;
        }
        exitSelection();
        Ui.toast(this, "Собираю PDF из " + photos.size() + " фото…");
        io.execute(() -> {
            Uri uri = null;
            try {
                PdfDoc.init(this);
                java.io.File tmp = new java.io.File(getCacheDir(), "photos.pdf");
                PdfDoc.fromImages(this, photos, tmp);
                String name = "Фото " + new java.text.SimpleDateFormat("yyyy-MM-dd HH-mm", Ui.RU).format(new java.util.Date()) + ".pdf";
                uri = PdfDoc.saveToDocuments(this, tmp, name);
                PdfRecents.add(this, uri, name);
                tmp.delete();
            } catch (Exception e) {
                android.util.Log.w("Main", "pdf from photos failed", e);
            }
            Uri result = uri;
            main.post(() -> {
                if (result == null) Ui.toast(this, "Не удалось создать PDF");
                else openPdf(result);
            });
        });
    }

    private void returnPick(List<MediaItem> items) {
        Intent r = new Intent();
        ClipData clip = ClipData.newUri(getContentResolver(), "media", items.get(0).uri);
        for (int i = 1; i < items.size(); i++) clip.addItem(new ClipData.Item(items.get(i).uri));
        r.setClipData(clip);
        if (items.size() == 1) r.setData(items.get(0).uri);
        r.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        setResult(RESULT_OK, r);
        finish();
    }
}
