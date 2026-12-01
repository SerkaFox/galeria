package home.gallery;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

/**
 * Two-finger pinch over a scrolling child. While pinching, the child is scaled visually; when the
 * fingers lift, the host re-lays the content out at the new zoom and re-renders it sharp.
 */
public class PinchFrame extends FrameLayout {
    interface Listener {
        void onPinchEnd(float factor, float focusX, float focusY);
    }

    private final ScaleGestureDetector detector;
    private Listener listener;
    private float factor = 1f, focusX, focusY;
    private boolean pinching;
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
    }

    void setListener(Listener l) {
        listener = l;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        if (e.getPointerCount() >= 2) {
            pinching = true;
            detector.onTouchEvent(e);
            return true;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        detector.onTouchEvent(e);
        int a = e.getActionMasked();
        if (pinching && (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_POINTER_UP)) {
            pinching = false;
            View child = getChildAt(0);
            child.setScaleX(1f);
            child.setScaleY(1f);
            if (listener != null && Math.abs(factor - 1f) > 0.02f) listener.onPinchEnd(factor, focusX, focusY);
            factor = 1f;
        }
        return true;
    }
}
