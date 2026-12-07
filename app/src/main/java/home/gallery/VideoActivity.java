package home.gallery;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.Rational;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.InputStream;

/**
 * Video player: double-tap to skip, swipe to seek / change volume / brightness, speed, loop,
 * fit/fill, rotation lock, resume where you stopped, picture-in-picture.
 */
public class VideoActivity extends Activity implements TextureView.SurfaceTextureListener {
    static final String EXTRA_PATH = "path";

    private static final float[] SPEEDS = {0.2f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private static final int SKIP_MS = 10_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            main.postDelayed(this, 250);
        }
    };
    private final Runnable autoHide = () -> showControls(false);
    private final Runnable hideHint = () -> this.hint.animate().alpha(0f).setDuration(200).start();

    private MediaPlayer player;
    private Surface surface;
    private TextureView texture;
    private View topBar, bottomBar;
    private ImageButton playButton, loopButton;
    private TextView titleView, speedView, posView, durView, hint;
    private SeekBar seek;
    private AudioManager audio;
    private AudioFocusRequest focusRequest;
    private SharedPreferences prefs;
    private String resumeKey;

    private Uri uri;
    private String path;
    private boolean prepared, fill, seeking, loop, controlsVisible = true, wasPlaying;
    private int videoW, videoH, duration, resumeAt = -1;
    private float speed = 1f;

    // swipe gesture state
    private int mode; // 0 none, 1 seek, 2 volume, 3 brightness
    private float downX, downY, startValue;
    private int seekTarget;

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            pause(); // headphones unplugged
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        uri = getIntent().getData();
        path = getIntent().getStringExtra(EXTRA_PATH);
        if (uri == null && path == null) {
            finish();
            return;
        }
        prefs = getSharedPreferences("video", MODE_PRIVATE);
        resumeKey = "pos:" + (path != null ? path : uri.toString());
        audio = getSystemService(AudioManager.class);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setDecorFitsSystemWindows(false);
        buildUi();
        if (state != null) resumeAt = state.getInt("pos", -1);
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        hideSystemBars();
    }

    // --- UI ---

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        texture = new TextureView(this);
        texture.setSurfaceTextureListener(this);
        root.addView(texture, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> applyScale());

        hint = new TextView(this);
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        hint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hint.setShadowLayer(8, 0, 0, 0xC0000000);
        hint.setGravity(Gravity.CENTER);
        hint.setAlpha(0f);
        root.addView(hint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // top bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundResource(R.drawable.scrim_top);
        top.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), Ui.dp(this, 24));
        top.addView(button(R.drawable.ic_back, "Назад", v -> finish()));
        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        titleView.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        titleView.setText(displayName());
        top.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        speedView = new TextView(this);
        speedView.setTextColor(Color.WHITE);
        speedView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        speedView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        speedView.setGravity(Gravity.CENTER);
        speedView.setBackgroundResource(borderless());
        speedView.setOnClickListener(v -> cycleSpeed());
        speedView.setContentDescription("Скорость");
        top.addView(speedView, new LinearLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 48)));
        loopButton = button(R.drawable.ic_repeat, "Повтор", v -> toggleLoop());
        top.addView(loopButton);
        top.addView(button(R.drawable.ic_rotate, "Повернуть", v -> rotate()));
        topBar = top;
        root.addView(top, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // center play / pause
        playButton = new ImageButton(this);
        playButton.setImageResource(R.drawable.ic_play);
        playButton.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        playButton.setBackground(getDrawable(R.drawable.check_bg));
        playButton.setBackgroundTintList(ColorStateList.valueOf(0x66000000));
        playButton.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int pp = Ui.dp(this, 18);
        playButton.setPadding(pp, pp, pp, pp);
        playButton.setContentDescription("Воспроизвести");
        playButton.setOnClickListener(v -> togglePlay());
        int ps = Ui.dp(this, 76);
        root.addView(playButton, new FrameLayout.LayoutParams(ps, ps, Gravity.CENTER));

        // bottom bar
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackgroundResource(R.drawable.scrim_bottom);
        bottom.setPadding(Ui.dp(this, 12), Ui.dp(this, 32), Ui.dp(this, 4), Ui.dp(this, 8));
        posView = timeLabel();
        bottom.addView(posView);
        seek = new SeekBar(this);
        seek.setProgressTintList(ColorStateList.valueOf(0xFF7AA7FF));
        seek.setThumbTintList(ColorStateList.valueOf(0xFF7AA7FF));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x66FFFFFF));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) posView.setText(Ui.duration(p));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                seeking = true;
                main.removeCallbacks(autoHide);
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                seekTo(s.getProgress());
                scheduleHide();
            }
        });
        bottom.addView(seek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        durView = timeLabel();
        bottom.addView(durView);
        bottom.addView(button(R.drawable.ic_aspect, "Вписать / заполнить", v -> toggleFill()));
        bottomBar = bottom;
        root.addView(bottom, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        int topPad = top.getPaddingTop(), bottomPad = bottom.getPaddingBottom();
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top.setPadding(bars.left + Ui.dp(this, 4), topPad + bars.top, bars.right + Ui.dp(this, 4), top.getPaddingBottom());
            bottom.setPadding(bars.left + Ui.dp(this, 12), bottom.getPaddingTop(), bars.right + Ui.dp(this, 4), bottomPad + bars.bottom);
            return WindowInsets.CONSUMED;
        });

        GestureDetector gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                showControls(!controlsVisible);
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                float w = texture.getWidth();
                if (e.getX() < w / 3) skip(-SKIP_MS);
                else if (e.getX() > w * 2 / 3) skip(SKIP_MS);
                else togglePlay();
                return true;
            }
        });
        root.setOnTouchListener((v, e) -> {
            gestures.onTouchEvent(e);
            onSwipe(e);
            return true;
        });
        setContentView(root);
        updateSpeedLabel();
        updateLoopButton();
    }

    private ImageButton button(int icon, String label, View.OnClickListener click) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(icon);
        b.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        b.setBackgroundResource(borderless());
        b.setContentDescription(label);
        b.setTooltipText(label);
        b.setOnClickListener(click);
        int s = Ui.dp(this, 48);
        b.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return b;
    }

    private TextView timeLabel() {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setFontFeatureSettings("tnum");
        t.setText("0:00");
        return t;
    }

    private int borderless() {
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        return tv.resourceId;
    }

    private String displayName() {
        if (path != null) return path.substring(path.lastIndexOf('/') + 1);
        MediaItem m = MediaRepo.single(this, uri, null);
        return m.name;
    }

    // --- player ---

    @Override
    public void onSurfaceTextureAvailable(@NonNull SurfaceTexture st, int w, int h) {
        surface = new Surface(st);
        open();
    }

    @Override
    public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture st, int w, int h) {
        applyScale();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture st) {
        release();
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(@NonNull SurfaceTexture st) {
    }

    private void open() {
        release();
        if (isEmptyFile()) {
            // Пустой файл (например, недописанная запись эфира): MediaPlayer на нём не ошибается,
            // а падает — поэтому проверяем заранее.
            Ui.toast(this, "Видео пустое — файл не дописан или повреждён");
            finish();
            return;
        }
        player = new MediaPlayer();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
        try {
            if (path != null) player.setDataSource(path);
            else player.setDataSource(this, uri);
        } catch (Exception e) {
            Ui.toast(this, "Не удалось открыть видео");
            finish();
            return;
        }
        // На битом файле setDataSource не всегда бросает исключение: плеер молча уходит в состояние
        // ошибки, и следующий вызов (раньше — prepareAsync) ронял всё приложение IllegalStateException.
        try {
            prepare();
        } catch (IllegalStateException e) {
            Log.w("Video", "player in error state for " + (path != null ? path : uri), e);
            release();
            Ui.toast(this, "Не удалось воспроизвести видео: файл повреждён");
            finish();
        }
    }

    /** Есть ли в файле хоть один байт (по пути или по content://-ссылке). */
    private boolean isEmptyFile() {
        try {
            if (path != null) return new File(path).length() == 0;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                return in == null || in.read() < 0;
            }
        } catch (Exception e) {
            return false;   // не смогли проверить — пусть разбирается сам плеер
        }
    }

    private void prepare() {
        player.setSurface(surface);
        player.setLooping(loop);
        player.setOnVideoSizeChangedListener((mp, w, h) -> {
            videoW = w;
            videoH = h;
            applyScale();
        });
        player.setOnPreparedListener(mp -> {
            prepared = true;
            duration = mp.getDuration();
            seek.setMax(duration);
            durView.setText(Ui.duration(duration));
            int saved = prefs.getInt(resumeKey, 0);
            int at = resumeAt >= 0 ? resumeAt : saved;
            if (at > 0 && at < duration - 3000) {
                mp.seekTo(at, MediaPlayer.SEEK_CLOSEST);
                if (resumeAt < 0) showHint("Продолжение с " + Ui.duration(at));
            }
            resumeAt = -1;
            autoOrientation();
            play();
        });
        player.setOnCompletionListener(mp -> {
            prefs.edit().remove(resumeKey).apply();
            updatePlayButton();
            showControls(true);
        });
        player.setOnErrorListener((mp, what, extra) -> {
            Ui.toast(this, "Не удалось воспроизвести видео");
            finish();
            return true;
        });
        player.prepareAsync();
    }

    private void release() {
        main.removeCallbacks(tick);
        if (player == null) return;
        savePosition();
        player.release();
        player = null;
        prepared = false;
    }

    private boolean isPlaying() {
        return prepared && player != null && player.isPlaying();
    }

    private void play() {
        if (!prepared) return;
        if (focusRequest == null) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setOnAudioFocusChangeListener(change -> {
                        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause();
                    }).build();
        }
        audio.requestAudioFocus(focusRequest);
        if (player.getCurrentPosition() >= duration - 100) player.seekTo(0);
        applySpeed();
        player.start();
        main.removeCallbacks(tick);
        main.post(tick);
        updatePlayButton();
        scheduleHide();
    }

    private void pause() {
        if (!isPlaying()) return;
        player.pause();
        savePosition();
        updatePlayButton();
        showControls(true);
    }

    private void togglePlay() {
        if (isPlaying()) pause();
        else play();
    }

    private void seekTo(int ms) {
        if (!prepared) return;
        player.seekTo(Math.max(0, Math.min(duration, ms)), MediaPlayer.SEEK_CLOSEST);
        updateProgress();
    }

    private void skip(int delta) {
        if (!prepared) return;
        seekTo(player.getCurrentPosition() + delta);
        showHint(delta > 0 ? "+10 с" : "−10 с");
    }

    private void savePosition() {
        if (player == null || !prepared) return;
        int pos = player.getCurrentPosition();
        // Only worth remembering for longer videos, and not when practically finished.
        if (duration > 60_000 && pos > 5_000 && pos < duration - 5_000) prefs.edit().putInt(resumeKey, pos).apply();
        else prefs.edit().remove(resumeKey).apply();
    }

    private void updateProgress() {
        if (!prepared || player == null || seeking) return;
        int pos = player.getCurrentPosition();
        seek.setProgress(pos);
        posView.setText(Ui.duration(pos));
    }

    private void updatePlayButton() {
        boolean p = isPlaying();
        playButton.setImageResource(p ? R.drawable.ic_pause : R.drawable.ic_play);
        playButton.setContentDescription(p ? "Пауза" : "Воспроизвести");
    }

    private void cycleSpeed() {
        main.removeCallbacks(autoHide);
        android.widget.PopupMenu pm = new android.widget.PopupMenu(this, speedView);
        for (int i = 0; i < SPEEDS.length; i++) {
            pm.getMenu().add(0, i, i, label(SPEEDS[i])).setCheckable(true).setChecked(SPEEDS[i] == speed);
        }
        pm.getMenu().setGroupCheckable(0, true, true);
        pm.setOnMenuItemClickListener(item -> {
            speed = SPEEDS[item.getItemId()];
            applySpeed();
            updateSpeedLabel();
            showHint("Скорость " + speedLabel());
            return true;
        });
        pm.setOnDismissListener(m -> scheduleHide());
        pm.show();
    }

    private void applySpeed() {
        if (!prepared) return;
        boolean wasPaused = !player.isPlaying();
        try {
            player.setPlaybackParams(new PlaybackParams().setSpeed(speed));
        } catch (Exception ignored) {
            // some codecs refuse
        }
        // setPlaybackParams starts playback; keep a paused player paused.
        if (wasPaused && player.isPlaying()) player.pause();
    }

    private String speedLabel() {
        return label(speed);
    }

    private static String label(float s) {
        return (s == (int) s ? String.valueOf((int) s) : String.valueOf(s)).replace('.', ',') + "×";
    }

    private void updateSpeedLabel() {
        speedView.setText(speedLabel());
    }

    private void toggleLoop() {
        loop = !loop;
        if (player != null) player.setLooping(loop);
        updateLoopButton();
        showHint(loop ? "Повтор включён" : "Повтор выключен");
        scheduleHide();
    }

    private void updateLoopButton() {
        loopButton.setAlpha(loop ? 1f : 0.45f);
    }

    private void toggleFill() {
        fill = !fill;
        applyScale();
        showHint(fill ? "Заполнить экран" : "Вписать в экран");
        scheduleHide();
    }

    private void applyScale() {
        if (texture == null || videoW == 0 || videoH == 0) return;
        float w = texture.getWidth(), h = texture.getHeight();
        if (w == 0 || h == 0) return;
        float s = fill ? Math.max(w / videoW, h / videoH) : Math.min(w / videoW, h / videoH);
        Matrix m = new Matrix();
        m.setScale(videoW * s / w, videoH * s / h, w / 2f, h / 2f);
        texture.setTransform(m);
        texture.invalidate();
    }

    private void autoOrientation() {
        if (videoW == 0 || videoH == 0) return;
        setRequestedOrientation(videoW > videoH ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
    }

    private void rotate() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(landscape ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        scheduleHide();
    }

    // --- controls visibility ---

    private void showControls(boolean show) {
        controlsVisible = show;
        main.removeCallbacks(autoHide);
        for (View v : new View[]{topBar, bottomBar, playButton}) {
            v.animate().cancel();
            if (show) {
                v.setVisibility(View.VISIBLE);
                v.animate().alpha(1f).setDuration(150).start();
            } else {
                v.animate().alpha(0f).setDuration(150).withEndAction(() -> v.setVisibility(View.GONE)).start();
            }
        }
        if (show) scheduleHide();
    }

    private void scheduleHide() {
        main.removeCallbacks(autoHide);
        if (isPlaying()) main.postDelayed(autoHide, 3000);
    }

    private void showHint(String text) {
        hint.setText(text);
        hint.animate().cancel();
        hint.setAlpha(1f);
        main.removeCallbacks(hideHint);
        main.postDelayed(hideHint, 800);
    }

    private void hideSystemBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsets.Type.systemBars());
    }

    // --- swipe gestures ---

    private void onSwipe(MotionEvent e) {
        float w = texture.getWidth(), h = texture.getHeight();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                mode = 0;
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (mode == 0) {
                    float slop = Ui.dp(this, 16);
                    // Ignore swipes starting at the screen edges: those are system gestures.
                    if (downY < h * 0.08f || downY > h * 0.92f) break;
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) && prepared) {
                        mode = 1;
                        startValue = player.getCurrentPosition();
                    } else if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) {
                        if (downX > w / 2) {
                            mode = 2;
                            startValue = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                        } else {
                            mode = 3;
                            float b = getWindow().getAttributes().screenBrightness;
                            startValue = b < 0 ? 0.5f : b;
                        }
                    }
                }
                if (mode == 1) {
                    // A full-width swipe covers 90 s (or the whole video if shorter).
                    float range = Math.min(duration, 90_000);
                    seekTarget = (int) Math.max(0, Math.min(duration, startValue + dx / w * range));
                    int diff = (int) ((seekTarget - startValue) / 1000);
                    showHint(Ui.duration(seekTarget) + "\n" + (diff >= 0 ? "+" : "−") + Math.abs(diff) + " с");
                } else if (mode == 2) {
                    int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int vol = Math.round(Math.max(0, Math.min(max, startValue - dy / (h * 0.6f) * max)));
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0);
                    showHint("Громкость " + Math.round(vol * 100f / max) + "%");
                } else if (mode == 3) {
                    float b = Math.max(0.01f, Math.min(1f, startValue - dy / (h * 0.6f)));
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = b;
                    getWindow().setAttributes(lp);
                    showHint("Яркость " + Math.round(b * 100) + "%");
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (mode == 1) seekTo(seekTarget);
                mode = 0;
                break;
        }
    }

    // --- lifecycle ---

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (!isPlaying() || videoW == 0) return;
        Rational ratio = new Rational(videoW, videoH);
        float r = ratio.floatValue();
        if (r > 2.39f) ratio = new Rational(239, 100);
        else if (r < 1 / 2.39f) ratio = new Rational(100, 239);
        try {
            enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(ratio).build());
        } catch (Exception ignored) {
            // PiP disabled by the user
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean pip, Configuration c) {
        super.onPictureInPictureModeChanged(pip, c);
        if (pip) {
            for (View v : new View[]{topBar, bottomBar, playButton}) v.setVisibility(View.GONE);
        } else {
            showControls(true);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (isInPictureInPictureMode()) return;
        wasPlaying = isPlaying();
        pause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        if (wasPlaying) play();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // PiP window closed by the user.
        if (isInPictureInPictureMode() || isPlaying()) pause();
        savePosition();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        if (player != null && prepared) out.putInt("pos", player.getCurrentPosition());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        main.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(noisy);
        } catch (IllegalArgumentException ignored) {
            // never registered (finished early)
        }
        if (focusRequest != null) audio.abandonAudioFocusRequest(focusRequest);
        release();
    }
}
