package home.gallery;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/**
 * Draggable scroll thumb with a date bubble. RecyclerView's built-in one shrinks to a few pixels on
 * long lists, which is useless for a gallery with thousands of photos.
 */
public class FastScroller extends View {
    interface Labeler {
        String label(int position);
    }

    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final int thumbW, thumbH, margin, touchW, bubblePad, bubbleH;
    private final Runnable hide = () -> fade(0f);

    private RecyclerView rv;
    private Labeler labeler;
    private float thumbTop, alpha;
    private boolean dragging;
    private int position;
    private ValueAnimator fader;

    public FastScroller(Context c, AttributeSet attrs) {
        super(c, attrs);
        thumbW = Ui.dp(c, 6);
        thumbH = Ui.dp(c, 52);
        margin = Ui.dp(c, 4);
        touchW = Ui.dp(c, 40);
        bubblePad = Ui.dp(c, 14);
        bubbleH = Ui.dp(c, 40);
        int accent = c.getColor(R.color.accent);
        thumbPaint.setColor(accent);
        bubblePaint.setColor(accent);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(Ui.dp(c, 16));
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    void attach(RecyclerView rv, Labeler labeler) {
        this.rv = rv;
        this.labeler = labeler;
        rv.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView r, int dx, int dy) {
                if (dragging) return;
                sync();
                if (dy != 0) show();
            }
        });
    }

    private boolean scrollable() {
        return rv != null && rv.computeVerticalScrollRange() > rv.getHeight() * 3;
    }

    private void sync() {
        int range = rv.computeVerticalScrollRange() - rv.computeVerticalScrollExtent();
        float f = range <= 0 ? 0 : rv.computeVerticalScrollOffset() / (float) range;
        thumbTop = f * (getHeight() - thumbH);
        invalidate();
    }

    private void show() {
        if (!scrollable()) return;
        removeCallbacks(hide);
        fade(1f);
        postDelayed(hide, 1500);
    }

    private void fade(float to) {
        if (fader != null) fader.cancel();
        fader = ValueAnimator.ofFloat(alpha, to).setDuration(180);
        fader.addUpdateListener(a -> {
            alpha = (float) a.getAnimatedValue();
            invalidate();
        });
        fader.start();
    }

    @Override
    protected void onDraw(@NonNull Canvas c) {
        if (alpha <= 0f) return;
        int w = getWidth();
        thumbPaint.setAlpha((int) (255 * alpha));
        float tw = dragging ? thumbW * 1.6f : thumbW;
        rect.set(w - margin - tw, thumbTop, w - margin, thumbTop + thumbH);
        c.drawRoundRect(rect, tw / 2, tw / 2, thumbPaint);
        if (!dragging || labeler == null) return;
        String label = labeler.label(position);
        if (label == null) return;
        float textW = textPaint.measureText(label);
        float right = w - margin - tw - Ui.dp(getContext(), 16);
        float cy = Math.max(bubbleH / 2f, Math.min(getHeight() - bubbleH / 2f, thumbTop + thumbH / 2f));
        rect.set(right - textW - bubblePad * 2, cy - bubbleH / 2f, right, cy + bubbleH / 2f);
        c.drawRoundRect(rect, bubbleH / 2f, bubbleH / 2f, bubblePaint);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        c.drawText(label, rect.left + bubblePad, cy - (fm.ascent + fm.descent) / 2, textPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // Only grab touches on a visible thumb; everything else falls through to the grid.
                if (alpha < 0.5f || e.getX() < getWidth() - touchW
                        || e.getY() < thumbTop - thumbH / 2f || e.getY() > thumbTop + thumbH * 1.5f) {
                    return false;
                }
                dragging = true;
                removeCallbacks(hide);
                getParent().requestDisallowInterceptTouchEvent(true);
                scrollTo(e.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) scrollTo(e.getY());
                return dragging;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!dragging) return false;
                dragging = false;
                postDelayed(hide, 1500);
                invalidate();
                return true;
        }
        return dragging;
    }

    private void scrollTo(float y) {
        thumbTop = Math.max(0, Math.min(getHeight() - thumbH, y - thumbH / 2f));
        float f = thumbTop / Math.max(1, getHeight() - thumbH);
        RecyclerView.Adapter<?> a = rv.getAdapter();
        int count = a == null ? 0 : a.getItemCount();
        if (count == 0) return;
        position = Math.round(f * (count - 1));
        ((LinearLayoutManager) rv.getLayoutManager()).scrollToPositionWithOffset(position, 0);
        invalidate();
    }
}
