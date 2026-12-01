package home.gallery;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

/**
 * Two-finger pinch and double tap over a scrolling child. While pinching, the child is scaled
 * visually; when the fingers lift, the host re-lays the content out at the new zoom and re-renders
 * it sharp.
 *
 * Works in dispatchTouchEvent rather than onInterceptTouchEvent: the first finger usually starts
 * scrolling the list before the second one lands, and a scrolling RecyclerView blocks its parents'
 * interception, so an intercept-based pinch never sees the second finger.
 */
public class PinchFrame extends FrameLayout {
    interface Listener {
        void onPinchEnd(float factor, float focusX, float focusY);

        void onDoubleTap(float x, float y);
    }

    private final ScaleGestureDetector detector;
    private final GestureDetector taps;
    private Listener listener;
    private float factor = 1f, focusX, focusY;
    private boolean pinching, applied;
    boolean doubleTapEnabled = true;
    float minFactor = 0.25f, maxFactor = 4f;

    public PinchFrame(Context c) {
        super(c);
        detector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(@NonNull ScaleGestureDetector d) {
                factor = 1f;
                focusX = d.getFocusX();
                focusY = d.getFocusY();
                View child = getChildAt(0);
                child.setPivotX(focusX);
                child.setPivotY(focusY);
                return true;
            }

            @Override
            public boolean onScale(@NonNull ScaleGestureDetector d) {
                factor = Math.max(minFactor, Math.min(maxFactor, factor * d.getScaleFactor()));
                View child = getChildAt(0);
                child.setScaleX(factor);
                child.setScaleY(factor);
                return true;
            }
        });
        detector.setQuickScaleEnabled(false);
        taps = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                if (!doubleTapEnabled || listener == null) return false;
                listener.onDoubleTap(e.getX(), e.getY());
                return true;
            }
        });
    }

    void setListener(Listener l) {
        listener = l;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            pinching = false;
            applied = false;
        }
        if (!pinching && a == MotionEvent.ACTION_POINTER_DOWN) {
            pinching = true;
            // Take the gesture away from the list (and from a pen stroke in progress).
            MotionEvent cancel = MotionEvent.obtain(e);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
        }
        detector.onTouchEvent(e);
        if (!pinching) {
            taps.onTouchEvent(e);
            return super.dispatchTouchEvent(e);
        }
        // Apply as soon as one finger lifts; swallow the rest until the last finger is up.
        if (!applied && (a == MotionEvent.ACTION_POINTER_UP || a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)) {
            applied = true;
            View child = getChildAt(0);
            child.setScaleX(1f);
            child.setScaleY(1f);
            if (listener != null && Math.abs(factor - 1f) > 0.02f) listener.onPinchEnd(factor, focusX, focusY);
            factor = 1f;
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) pinching = false;
        return true;
    }
}
