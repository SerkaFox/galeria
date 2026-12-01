package home.gallery;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;

import java.util.Collections;
import java.util.List;

/** One rendered PDF page plus the overlay for the active tool. */
public class PdfPageView extends View {
    static final int TOOL_VIEW = 0, TOOL_EDIT_TEXT = 1, TOOL_ADD_TEXT = 2, TOOL_PEN = 3, TOOL_MARKER = 4;

    interface Host {
        int tool();

        PdfDoc.Stroke newStroke();

        void onTap(PdfPageView view, float px, float py);

        void onStrokeFinished(int page, PdfDoc.Stroke s);
    }

    private final Host host;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF(), tmp = new RectF();
    private final Path path = new Path();
    private final GestureDetector taps;

    int page = -1, version = -1;
    float pageW = 595, pageH = 842;
    private Bitmap bitmap;
    private List<PdfDoc.Line> lines = Collections.emptyList();
    private List<PdfDoc.Stroke> strokes = Collections.emptyList();
    private PdfDoc.Stroke current;

    public PdfPageView(Context c, Host host) {
        super(c);
        this.host = host;
        int accent = c.getColor(R.color.accent);
        boxPaint.setColor(accent);
        boxPaint.setAlpha(28);
        boxStroke.setColor(accent);
        boxStroke.setAlpha(150);
        boxStroke.setStyle(Paint.Style.STROKE);
        boxStroke.setStrokeWidth(Ui.dp(c, 1));
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        taps = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapUp(@NonNull MotionEvent e) {
                float k = scale();
                host.onTap(PdfPageView.this, e.getX() / k, e.getY() / k);
                return true;
            }
        });
    }

    /** Keeps the current bitmap when only the zoom changed, so nothing flashes while re-rendering. */
    void bind(int page, float w, float h, int version) {
        if (page != this.page || version != this.version) bitmap = null;
        this.page = page;
        this.version = version;
        pageW = w;
        pageH = h;
        lines = Collections.emptyList();
        strokes = Collections.emptyList();
        current = null;
        requestLayout();
        invalidate();
    }

    void setBitmap(Bitmap b) {
        bitmap = b;
        invalidate();
    }

    void setLines(List<PdfDoc.Line> l) {
        lines = l != null ? l : Collections.<PdfDoc.Line>emptyList();
        invalidate();
    }

    void setStrokes(List<PdfDoc.Stroke> s) {
        strokes = s != null ? s : Collections.<PdfDoc.Stroke>emptyList();
        invalidate();
    }

    float scale() {
        return getWidth() / pageW;
    }

    @Override
    protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws);
        setMeasuredDimension(w, Math.round(w * pageH / pageW));
    }

    @Override
    protected void onDraw(@NonNull Canvas c) {
        c.drawColor(Color.WHITE);
        if (bitmap != null) {
            src.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
            dst.set(0, 0, getWidth(), getHeight());
            c.drawBitmap(bitmap, src, dst, bitmapPaint);
        }
        float k = scale();
        if (host.tool() == TOOL_EDIT_TEXT) {
            for (PdfDoc.Line l : lines) {
                tmp.set(l.box.left * k, l.box.top * k, l.box.right * k, l.box.bottom * k);
                c.drawRect(tmp, boxPaint);
                c.drawRect(tmp, boxStroke);
            }
        }
        for (PdfDoc.Stroke s : strokes) drawStroke(c, s, k);
        if (current != null) drawStroke(c, current, k);
    }

    private void drawStroke(Canvas c, PdfDoc.Stroke s, float k) {
        if (s.points.isEmpty()) return;
        path.reset();
        PointF p0 = s.points.get(0);
        path.moveTo(p0.x * k, p0.y * k);
        for (int i = 1; i < s.points.size(); i++) path.lineTo(s.points.get(i).x * k, s.points.get(i).y * k);
        if (s.points.size() == 1) path.lineTo(p0.x * k + 0.1f, p0.y * k);
        strokePaint.setColor(s.color);
        strokePaint.setAlpha(s.highlight ? 90 : 255);
        strokePaint.setStrokeWidth(s.width * k);
        strokePaint.setStrokeCap(s.highlight ? Paint.Cap.SQUARE : Paint.Cap.ROUND);
        c.drawPath(path, strokePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int tool = host.tool();
        if (tool == TOOL_EDIT_TEXT || tool == TOOL_ADD_TEXT) return taps.onTouchEvent(e);
        if (tool != TOOL_PEN && tool != TOOL_MARKER) return false;
        float k = scale();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // Drawing: one finger draws, so the list must not scroll.
                getParent().requestDisallowInterceptTouchEvent(true);
                current = host.newStroke();
                current.points.add(new PointF(e.getX() / k, e.getY() / k));
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (current == null) return false;
                for (int i = 0; i < e.getHistorySize(); i++) {
                    current.points.add(new PointF(e.getHistoricalX(i) / k, e.getHistoricalY(i) / k));
                }
                current.points.add(new PointF(e.getX() / k, e.getY() / k));
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (current != null) host.onStrokeFinished(page, current);
                current = null;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                current = null;
                invalidate();
                return true;
        }
        return true;
    }
}
