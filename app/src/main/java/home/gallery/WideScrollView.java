package home.gallery;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;

/**
 * HorizontalScrollView that honours an explicit child width. The stock one always measures its
 * child with an UNSPECIFIED width, so a zoomed-in (wider than the screen) page list got squeezed
 * back to screen width and zoom did nothing.
 */
public class WideScrollView extends HorizontalScrollView {
    public WideScrollView(Context c) {
        super(c);
    }

    @Override
    protected void measureChildWithMargins(View child, int widthSpec, int widthUsed, int heightSpec, int heightUsed) {
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        if (lp.width > 0) {
            int h = getChildMeasureSpec(heightSpec, getPaddingTop() + getPaddingBottom() + heightUsed, lp.height);
            child.measure(MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY), h);
            return;
        }
        super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed);
    }
}
