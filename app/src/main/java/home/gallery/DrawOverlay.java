package home.gallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Annotation layer: pencil, arrows, ovals and boxes. In "auto" mode a straight stroke becomes an
 * arrow and a closed loop becomes a clean oval. Points are stored relative to the image (0..1), so
 * the same shapes are replayed on the full-resolution photo when saving.
 */
public class DrawOverlay extends View {
    static final int AUTO = 0, PEN = 1, ARROW = 2, OVAL = 3, BOX = 4;

    static final class Shape {
        int type;
        final int color;
        final float width; // fraction of the image's shorter side
        final List<PointF> points = new ArrayList<>();

        Shape(int type, int color, float width) {
            this.type = type;
            this.color = color;
            this.width = width;
        }
    }

    interface Listener {
        void onShapesChanged();
    }

    final List<Shape> shapes = new ArrayList<>();
    private final RectF image = new RectF();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Shape current;
    private Listener listener;
    int tool = AUTO;
    int color = 0xFFFF3B30;
    float width = 0.011f;

    public DrawOverlay(Context c) {
        super(c);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setImage(RectF r) {
        image.set(r);
        invalidate();
    }

    void undo() {
        if (shapes.isEmpty()) return;
        shapes.remove(shapes.size() - 1);
        invalidate();
        if (listener != null) listener.onShapesChanged();
    }

    @Override
    protected void onDraw(@NonNull Canvas c) {
        if (image.isEmpty()) return;
        c.save();
        c.clipRect(image);
        c.translate(image.left, image.top);
        for (Shape s : shapes) draw(c, s, image.width(), image.height(), paint);
        if (current != null) draw(c, current, image.width(), image.height(), paint);
        c.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (image.isEmpty() || !isEnabled()) return false;
        float x = (e.getX() - image.left) / image.width(), y = (e.getY() - image.top) / image.height();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                current = new Shape(tool, color, width);
                current.points.add(new PointF(x, y));
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (current == null) return false;
                for (int i = 0; i < e.getHistorySize(); i++) {
                    current.points.add(new PointF((e.getHistoricalX(i) - image.left) / image.width(),
                            (e.getHistoricalY(i) - image.top) / image.height()));
                }
                current.points.add(new PointF(x, y));
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (current != null) finish(current);
                current = null;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                current = null;
                invalidate();
                return true;
        }
        return false;
    }

    private void finish(Shape s) {
        if (s.points.size() < 2) return;
        if (s.type == AUTO) s.type = recognize(s.points, image.width() / Math.max(1f, image.height()));
        RectF b = bounds(s.points);
        float aspect = image.width() / Math.max(1f, image.height());
        float size = Math.max(b.width() * aspect, b.height());
        if (s.type != PEN && size < 0.02f) return; // a tap, not a shape
        shapes.add(s);
        if (listener != null) listener.onShapesChanged();
    }

    /** Straight → arrow, closed loop → oval, anything else stays a pencil line. */
    static int recognize(List<PointF> pts, float aspect) {
        float length = 0;
        for (int i = 1; i < pts.size(); i++) length += dist(pts.get(i - 1), pts.get(i), aspect);
        PointF a = pts.get(0), z = pts.get(pts.size() - 1);
        float chord = dist(a, z, aspect);
        RectF b = bounds(pts);
        float diag = (float) Math.hypot(b.width() * aspect, b.height());
        if (length <= 0 || diag <= 0) return PEN;
        if (chord / length > 0.9f) return ARROW;
        if (chord < 0.3f * diag && length > 1.6f * diag && b.width() * aspect > 0.15f * diag && b.height() > 0.15f * diag) {
            return OVAL;
        }
        return PEN;
    }

    private static float dist(PointF p, PointF q, float aspect) {
        return (float) Math.hypot((p.x - q.x) * aspect, p.y - q.y);
    }

    private static RectF bounds(List<PointF> pts) {
        RectF r = new RectF(pts.get(0).x, pts.get(0).y, pts.get(0).x, pts.get(0).y);
        for (PointF p : pts) r.union(p.x, p.y);
        return r;
    }

    /** Draws a shape into a w×h area; used both on screen and on the saved photo. */
    static void draw(Canvas c, Shape s, float w, float h, Paint paint) {
        if (s.points.isEmpty()) return;
        float stroke = Math.max(1.5f, s.width * Math.min(w, h));
        paint.reset();
        paint.setAntiAlias(true);
        paint.setColor(s.color);
        paint.setStrokeWidth(stroke);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        PointF a = s.points.get(0), z = s.points.get(s.points.size() - 1);
        int type = s.type == AUTO ? PEN : s.type; // live preview of an unrecognised stroke
        switch (type) {
            case ARROW: {
                float x1 = a.x * w, y1 = a.y * h, x2 = z.x * w, y2 = z.y * h;
                double angle = Math.atan2(y2 - y1, x2 - x1);
                float head = Math.max(stroke * 4.5f, Math.min(w, h) * 0.035f);
                float hx = (float) (x2 - Math.cos(angle) * head * 0.8), hy = (float) (y2 - Math.sin(angle) * head * 0.8);
                c.drawLine(x1, y1, hx, hy, paint);
                Path tip = new Path();
                tip.moveTo(x2, y2);
                tip.lineTo((float) (x2 - head * Math.cos(angle - 0.45)), (float) (y2 - head * Math.sin(angle - 0.45)));
                tip.lineTo((float) (x2 - head * Math.cos(angle + 0.45)), (float) (y2 - head * Math.sin(angle + 0.45)));
                tip.close();
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                paint.setStrokeWidth(stroke * 0.6f);
                c.drawPath(tip, paint);
                break;
            }
            case OVAL: {
                RectF b = bounds(s.points);
                c.drawOval(b.left * w, b.top * h, b.right * w, b.bottom * h, paint);
                break;
            }
            case BOX: {
                float l = Math.min(a.x, z.x) * w, t = Math.min(a.y, z.y) * h, r = Math.max(a.x, z.x) * w, b = Math.max(a.y, z.y) * h;
                c.drawRoundRect(l, t, r, b, stroke, stroke, paint);
                break;
            }
            default: {
                Path p = new Path();
                p.moveTo(a.x * w, a.y * h);
                if (s.points.size() == 1) p.lineTo(a.x * w + 0.1f, a.y * h);
                // Midpoint quadratic smoothing: shaky finger lines come out round.
                for (int i = 1; i < s.points.size(); i++) {
                    PointF prev = s.points.get(i - 1), cur = s.points.get(i);
                    p.quadTo(prev.x * w, prev.y * h, (prev.x + cur.x) / 2 * w, (prev.y + cur.y) / 2 * h);
                }
                p.lineTo(z.x * w, z.y * h);
                c.drawPath(p, paint);
            }
        }
    }
}
