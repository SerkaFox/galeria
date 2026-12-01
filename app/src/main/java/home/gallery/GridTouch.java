package home.gallery;

import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

/** Grid gestures: pinch to change the column count, long-press-and-drag to select a range. */
final class GridTouch implements RecyclerView.OnItemTouchListener {
    interface Callback {
        void onPinch(boolean zoomIn);
    }

    private final RecyclerView rv;
    private final GridAdapter adapter;
    private final ScaleGestureDetector scale;
    private final int edge, maxSpeed;

    private boolean pinching, dragging, dragValue;
    private int dragStart, dragLast;
    private float lastX, lastY, accum = 1f;
    private int speed;

    private final Runnable autoScroll = new Runnable() {
        @Override
        public void run() {
            if (!dragging || speed == 0) return;
            rv.scrollBy(0, speed);
            update(lastX, lastY);
            rv.postOnAnimation(this);
        }
    };

    GridTouch(RecyclerView rv, GridAdapter adapter, Callback cb) {
        this.rv = rv;
        this.adapter = adapter;
        edge = Ui.dp(rv.getContext(), 72);
        maxSpeed = Ui.dp(rv.getContext(), 22);
        scale = new ScaleGestureDetector(rv.getContext(), new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(@NonNull ScaleGestureDetector d) {
                accum = 1f;
                return true;
            }

            @Override
            public boolean onScale(@NonNull ScaleGestureDetector d) {
                accum *= d.getScaleFactor();
                if (accum > 1.35f) {
                    cb.onPinch(true);
                    accum = 1f;
                } else if (accum < 0.74f) {
                    cb.onPinch(false);
                    accum = 1f;
                }
                return true;
            }
        });
    }

    void startDrag(int pos, boolean value) {
        dragging = true;
        dragStart = dragLast = pos;
        dragValue = value;
        adapter.beginDrag();
        adapter.dragRange(pos, pos, value);
    }

    @Override
    public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
        scale.onTouchEvent(e);
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pinching = false;
            dragging = false;
        }
        if (e.getPointerCount() >= 2) {
            pinching = true;
            stopDrag();
            return true;
        }
        if (dragging && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
            stopDrag();
            return false;
        }
        return dragging;
    }

    @Override
    public void onTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
        scale.onTouchEvent(e);
        int action = e.getActionMasked();
        if (pinching) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) pinching = false;
            return;
        }
        if (!dragging) return;
        if (action == MotionEvent.ACTION_MOVE) {
            lastX = e.getX();
            lastY = e.getY();
            update(lastX, lastY);
            int h = rv.getHeight();
            int newSpeed = 0;
            if (lastY < edge) newSpeed = -Math.round(maxSpeed * (edge - lastY) / edge);
            else if (lastY > h - edge) newSpeed = Math.round(maxSpeed * (lastY - (h - edge)) / edge);
            boolean start = speed == 0 && newSpeed != 0;
            speed = newSpeed;
            if (start) rv.postOnAnimation(autoScroll);
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            stopDrag();
        }
    }

    @Override
    public void onRequestDisallowInterceptTouchEvent(boolean disallow) {
    }

    private void update(float x, float y) {
        View child = rv.findChildViewUnder(Math.max(1, Math.min(x, rv.getWidth() - 1)), y);
        if (child == null) return;
        int pos = rv.getChildAdapterPosition(child);
        if (pos == RecyclerView.NO_POSITION || pos == dragLast || adapter.isHeader(pos)) return;
        dragLast = pos;
        adapter.dragRange(dragStart, pos, dragValue);
    }

    private void stopDrag() {
        dragging = false;
        speed = 0;
        rv.removeCallbacks(autoScroll);
    }
}
