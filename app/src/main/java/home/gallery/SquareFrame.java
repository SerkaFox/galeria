package home.gallery;

import android.content.Context;
import android.widget.FrameLayout;

/** FrameLayout whose height follows its width. */
public class SquareFrame extends FrameLayout {
    public SquareFrame(Context c) {
        super(c);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, widthSpec);
    }
}
