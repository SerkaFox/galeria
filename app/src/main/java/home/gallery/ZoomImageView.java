package home.gallery;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.OverScroller;

import androidx.annotation.NonNull;

/**
 * Pinch / double-tap zoom with panning and fling. Hands horizontal drags back to the parent pager
 * when not zoomed, or when the image is already at its edge.
 */
public class ZoomImageView extends ImageView {
    private static final float DOUBLE_TAP_ZOOM = 2.5f, MAX_ZOOM = 8f;

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private final RectF rect = new RectF();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private final OverScroller scroller;
    private final boolean ready;

    private float fitScale = 1f;
    private boolean zoomEnabled = true;
    private Runnable onTap;
    private ValueAnimator animator;

    public ZoomImageView(Context c) {
        super(c);
        setScaleType(ScaleType.MATRIX);
        scroller = new OverScroller(c);
        scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(@NonNull ScaleGestureDetector d) {
                if (!zoomEnabled || getDrawable() == null) return false;
                float s = scale();
                float target = Math.max(fitScale * 0.75f, Math.min(maxScale(), s * d.getScaleFactor()));
                matrix.postScale(target / s, target / s, d.getFocusX(), d.getFocusY());
                fixBounds();
                apply();
                return true;
            }

            @Override
            public void onScaleEnd(@NonNull ScaleGestureDetector d) {
                if (scale() < fitScale) animateTo(fitScale, getWidth() / 2f, getHeight() / 2f);
            }
        });
        // Quick scale (double-tap-and-drag) fights with our double tap; keep it simple.
        scaleDetector.setQuickScaleEnabled(false);
        gestureDetector = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                if (onTap != null) onTap.run();
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                if (!zoomEnabled || getDrawable() == null) return false;
                if (isZoomed()) animateTo(fitScale, e.getX(), e.getY());
                else animateTo(Math.min(fitScale * DOUBLE_TAP_ZOOM, maxScale()), e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2, float dx, float dy) {
                if (!isZoomed() || scaleDetector.isInProgress()) return false;
                displayRect(rect);
                boolean horizontal = Math.abs(dx) > Math.abs(dy);
                if (horizontal && ((dx < 0 && rect.left >= -1) || (dx > 0 && rect.right <= getWidth() + 1))) {
                    // Already at the edge: let the pager flip to the next photo.
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                matrix.postTranslate(-dx, -dy);
                fixBounds();
                apply();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, @NonNull MotionEvent e2, float vx, float vy) {
                if (!isZoomed()) return false;
                fling((int) vx, (int) vy);
                return true;
            }
        });
        ready = true;
    }

    void setOnTap(Runnable r) {
        onTap = r;
    }

    void setZoomEnabled(boolean on) {
        zoomEnabled = on;
        if (!on) resetZoom();
    }

    @Override
    public void setImageDrawable(Drawable d) {
        Drawable old = getDrawable();
        super.setImageDrawable(d);
        if (!ready || d == null) return;  // super's constructor may get here before fields exist
        boolean keep = old != null && old != d && isZoomed()
                && old.getIntrinsicWidth() > 0 && d.getIntrinsicWidth() > 0;
        if (keep) {
            // Full-resolution image replaced the thumbnail mid-zoom: keep the same view of it.
            matrix.preScale(old.getIntrinsicWidth() / (float) d.getIntrinsicWidth(),
                    old.getIntrinsicHeight() / (float) d.getIntrinsicHeight());
            computeFit();
            fixBounds();
            apply();
        } else {
            resetZoom();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        resetZoom();
    }

    void resetZoom() {
        if (animator != null) animator.cancel();
        scroller.forceFinished(true);
        Drawable d = getDrawable();
        if (d == null || getWidth() == 0 || getHeight() == 0) return;
        computeFit();
        float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        matrix.setScale(fitScale, fitScale);
        matrix.postTranslate((getWidth() - dw * fitScale) / 2f, (getHeight() - dh * fitScale) / 2f);
        apply();
    }

    boolean isZoomed() {
        return getDrawable() != null && scale() > fitScale * 1.02f;
    }

    private void computeFit() {
        Drawable d = getDrawable();
        if (d == null || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0 || getWidth() == 0) {
            fitScale = 1f;
            return;
        }
        fitScale = Math.min(getWidth() / (float) d.getIntrinsicWidth(), getHeight() / (float) d.getIntrinsicHeight());
    }

    private float maxScale() {
        return fitScale * MAX_ZOOM;
    }

    private float scale() {
        matrix.getValues(values);
        return values[Matrix.MSCALE_X];
    }

    private void displayRect(RectF r) {
        Drawable d = getDrawable();
        r.set(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        matrix.mapRect(r);
    }

    private void fixBounds() {
        if (getDrawable() == null) return;
        displayRect(rect);
        float w = getWidth(), h = getHeight(), dx = 0, dy = 0;
        if (rect.width() <= w) dx = (w - rect.width()) / 2f - rect.left;
        else if (rect.left > 0) dx = -rect.left;
        else if (rect.right < w) dx = w - rect.right;
        if (rect.height() <= h) dy = (h - rect.height()) / 2f - rect.top;
        else if (rect.top > 0) dy = -rect.top;
        else if (rect.bottom < h) dy = h - rect.bottom;
        matrix.postTranslate(dx, dy);
    }

    private void apply() {
        setImageMatrix(matrix);
    }

    private void animateTo(float target, float fx, float fy) {
        if (animator != null) animator.cancel();
        float start = scale();
        animator = ValueAnimator.ofFloat(0f, 1f).setDuration(220);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            float s = start + (target - start) * (float) a.getAnimatedValue();
            float k = s / scale();
            matrix.postScale(k, k, fx, fy);
            fixBounds();
            apply();
        });
        animator.start();
    }

    private void fling(int vx, int vy) {
        displayRect(rect);
        int startX = Math.round(-rect.left), startY = Math.round(-rect.top);
        int maxX = Math.max(0, Math.round(rect.width() - getWidth()));
        int maxY = Math.max(0, Math.round(rect.height() - getHeight()));
        scroller.forceFinished(true);
        scroller.fling(startX, startY, -vx, -vy, 0, maxX, 0, maxY);
        postOnAnimation(new Runnable() {
            int lastX = startX, lastY = startY;

            @Override
            public void run() {
                if (!scroller.computeScrollOffset()) return;
                int x = scroller.getCurrX(), y = scroller.getCurrY();
                matrix.postTranslate(lastX - x, lastY - y);
                lastX = x;
                lastY = y;
                fixBounds();
                apply();
                postOnAnimation(this);
            }
        });
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            scroller.forceFinished(true);
            getParent().requestDisallowInterceptTouchEvent(isZoomed());
        } else if (action == MotionEvent.ACTION_POINTER_DOWN && zoomEnabled) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        scaleDetector.onTouchEvent(e);
        gestureDetector.onTouchEvent(e);
        return true;
    }
}
