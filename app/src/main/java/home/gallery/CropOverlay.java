package home.gallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;

/** Crop frame over the displayed image: drag corners, edges or the whole frame; optional fixed aspect. */
public class CropOverlay extends View {
    private final Paint dim = new Paint();
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF image = new RectF();   // where the image is drawn, view px
    private final RectF frame = new RectF();   // crop frame, view px
    private final RectF norm = new RectF(0, 0, 1, 1);
    private final float touch, minSize, handleLen;
    private float aspect;                       // image-pixel width / height, 0 = free
    private float imageAspect = 1f;             // the image's own w/h
    private int mode;                           // 0 none, 1 move, 2..5 corners, 6..9 edges
    private float lastX, lastY;

    public CropOverlay(Context c) {
        super(c);
        dim.setColor(0xA0000000);
        border.setColor(Color.WHITE);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Ui.dp(c, 1.5f));
        grid.setColor(0x80FFFFFF);
        grid.setStrokeWidth(Ui.dp(c, 0.8f));
        handle.setColor(Color.WHITE);
        handle.setStrokeWidth(Ui.dp(c, 4));
        handle.setStrokeCap(Paint.Cap.ROUND);
        touch = Ui.dp(c, 28);
        minSize = Ui.dp(c, 56);
        handleLen = Ui.dp(c, 22);
    }

    /** The image rectangle on screen and its pixel aspect; keeps the normalized crop. */
    void setImage(RectF bounds, float imageAspect) {
        image.set(bounds);
        this.imageAspect = imageAspect;
        frame.set(image.left + norm.left * image.width(), image.top + norm.top * image.height(),
                image.left + norm.right * image.width(), image.top + norm.bottom * image.height());
        invalidate();
    }

    RectF getCrop() {
        return new RectF(norm);
    }

    void setCrop(RectF r) {
        norm.set(r);
        setImage(image, imageAspect);
    }

    /** 0 = free, -1 = original proportions, otherwise width/height. */
    void setAspect(float a) {
        aspect = a < 0 ? imageAspect : a;
        if (aspect > 0) {
            // Largest centered frame of that shape inside the image.
            float w = image.width(), h = image.height();
            float viewAspect = aspect; // image px and view px share proportions
            float fw = w, fh = w / viewAspect;
            if (fh > h) {
                fh = h;
                fw = h * viewAspect;
            }
            float cx = image.centerX(), cy = image.centerY();
            frame.set(cx - fw / 2, cy - fh / 2, cx + fw / 2, cy + fh / 2);
            syncNorm();
        }
        invalidate();
    }

    void reset() {
        aspect = 0;
        norm.set(0, 0, 1, 1);
        setImage(image, imageAspect);
    }

    private void syncNorm() {
        if (image.width() <= 0 || image.height() <= 0) return;
        norm.set((frame.left - image.left) / image.width(), (frame.top - image.top) / image.height(),
                (frame.right - image.left) / image.width(), (frame.bottom - image.top) / image.height());
    }

    @Override
    protected void onDraw(@NonNull Canvas c) {
        if (image.isEmpty()) return;
        c.drawRect(image.left, image.top, image.right, frame.top, dim);
        c.drawRect(image.left, frame.bottom, image.right, image.bottom, dim);
        c.drawRect(image.left, frame.top, frame.left, frame.bottom, dim);
        c.drawRect(frame.right, frame.top, image.right, frame.bottom, dim);
        float w3 = frame.width() / 3, h3 = frame.height() / 3;
        for (int i = 1; i < 3; i++) {
            c.drawLine(frame.left + w3 * i, frame.top, frame.left + w3 * i, frame.bottom, grid);
            c.drawLine(frame.left, frame.top + h3 * i, frame.right, frame.top + h3 * i, grid);
        }
        c.drawRect(frame, border);
        float l = handleLen;
        corner(c, frame.left, frame.top, l, l);
        corner(c, frame.right, frame.top, -l, l);
        corner(c, frame.left, frame.bottom, l, -l);
        corner(c, frame.right, frame.bottom, -l, -l);
    }

    private void corner(Canvas c, float x, float y, float dx, float dy) {
        c.drawLine(x, y, x + dx, y, handle);
        c.drawLine(x, y, x, y + dy, handle);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mode = hit(x, y);
                lastX = x;
                lastY = y;
                if (mode != 0) getParent().requestDisallowInterceptTouchEvent(true);
                return mode != 0;
            case MotionEvent.ACTION_MOVE:
                if (mode == 0) return false;
                drag(x - lastX, y - lastY);
                lastX = x;
                lastY = y;
                syncNorm();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mode = 0;
                return true;
        }
        return false;
    }

    private int hit(float x, float y) {
        boolean l = Math.abs(x - frame.left) < touch, r = Math.abs(x - frame.right) < touch;
        boolean t = Math.abs(y - frame.top) < touch, b = Math.abs(y - frame.bottom) < touch;
        if (l && t) return 2;
        if (r && t) return 3;
        if (l && b) return 4;
        if (r && b) return 5;
        boolean inY = y > frame.top && y < frame.bottom, inX = x > frame.left && x < frame.right;
        if (aspect == 0) {
            if (l && inY) return 6;
            if (r && inY) return 7;
            if (t && inX) return 8;
            if (b && inX) return 9;
        }
        if (frame.contains(x, y)) return 1;
        return 0;
    }

    private void drag(float dx, float dy) {
        RectF f = new RectF(frame);
        switch (mode) {
            case 1:
                dx = Math.max(image.left - f.left, Math.min(image.right - f.right, dx));
                dy = Math.max(image.top - f.top, Math.min(image.bottom - f.bottom, dy));
                f.offset(dx, dy);
                break;
            case 2: f.left += dx; f.top += dy; break;
            case 3: f.right += dx; f.top += dy; break;
            case 4: f.left += dx; f.bottom += dy; break;
            case 5: f.right += dx; f.bottom += dy; break;
            case 6: f.left += dx; break;
            case 7: f.right += dx; break;
            case 8: f.top += dy; break;
            case 9: f.bottom += dy; break;
        }
        if (mode != 1) {
            // Keep inside the image and not too small.
            f.left = Math.max(image.left, Math.min(f.left, f.right - minSize));
            f.top = Math.max(image.top, Math.min(f.top, f.bottom - minSize));
            f.right = Math.min(image.right, Math.max(f.right, f.left + minSize));
            f.bottom = Math.min(image.bottom, Math.max(f.bottom, f.top + minSize));
            if (aspect > 0) {
                // Width leads; the corner opposite the dragged one stays put.
                float h = f.width() / aspect;
                boolean topMoves = mode == 2 || mode == 3;
                if (topMoves) f.top = f.bottom - h;
                else f.bottom = f.top + h;
                if (f.top < image.top || f.bottom > image.bottom) return;
            }
        }
        frame.set(f);
    }
}
