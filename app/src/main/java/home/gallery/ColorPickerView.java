package home.gallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;

/** Saturation/brightness square plus a hue bar. */
public class ColorPickerView extends View {
    interface Listener {
        void onColor(int color);
    }

    private static final int[] HUES = {0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000};

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF square = new RectF(), bar = new RectF();
    private final float[] hsv = {0, 1, 1};
    private final float barH, gap, radius;
    private int dragging; // 1 square, 2 bar
    private Listener listener;

    public ColorPickerView(Context c) {
        super(c);
        barH = Ui.dp(c, 28);
        gap = Ui.dp(c, 18);
        radius = Ui.dp(c, 10);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Ui.dp(c, 3));
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setColor(int color) {
        Color.colorToHSV(color, hsv);
        invalidate();
    }

    int getColor() {
        return Color.HSVToColor(hsv);
    }

    @Override
    protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws);
        setMeasuredDimension(w, Math.round(w * 0.62f + gap + barH + radius * 2));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        square.set(radius, radius, w - radius, radius + w * 0.62f);
        bar.set(radius, square.bottom + gap, w - radius, square.bottom + gap + barH);
    }

    @Override
    protected void onDraw(@NonNull Canvas c) {
        int pure = Color.HSVToColor(new float[]{hsv[0], 1, 1});
        Shader sat = new LinearGradient(square.left, 0, square.right, 0, Color.WHITE, pure, Shader.TileMode.CLAMP);
        Shader val = new LinearGradient(0, square.top, 0, square.bottom, Color.WHITE, Color.BLACK, Shader.TileMode.CLAMP);
        fill.setShader(new ComposeShader(val, sat, PorterDuff.Mode.MULTIPLY));
        c.drawRoundRect(square, radius, radius, fill);
        fill.setShader(new LinearGradient(bar.left, 0, bar.right, 0, HUES, null, Shader.TileMode.CLAMP));
        c.drawRoundRect(bar, barH / 2, barH / 2, fill);
        fill.setShader(null);

        float sx = square.left + hsv[1] * square.width(), sy = square.top + (1 - hsv[2]) * square.height();
        thumb(c, sx, sy, getColor());
        thumb(c, bar.left + hsv[0] / 360f * bar.width(), bar.centerY(), pure);
    }

    private void thumb(Canvas c, float x, float y, int color) {
        fill.setColor(color);
        c.drawCircle(x, y, radius, fill);
        ring.setColor(0x66000000);
        c.drawCircle(x, y, radius + ring.getStrokeWidth() / 2, ring);
        ring.setColor(Color.WHITE);
        c.drawCircle(x, y, radius, ring);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            dragging = y <= square.bottom + gap / 2 ? 1 : 2;
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (dragging == 1) {
            hsv[1] = clamp((x - square.left) / square.width());
            hsv[2] = 1 - clamp((y - square.top) / square.height());
        } else if (dragging == 2) {
            hsv[0] = clamp((x - bar.left) / bar.width()) * 359.9f;
        }
        if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) dragging = 0;
        invalidate();
        if (listener != null) listener.onColor(getColor());
        return true;
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
