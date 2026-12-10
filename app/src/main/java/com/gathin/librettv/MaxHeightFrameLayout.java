package com.gathin.librettv;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * {@link FrameLayout} that caps its measured height so dialog lists and scrollable forms never
 * push the dialog footer actions off screen on compact landscape displays.
 */
public class MaxHeightFrameLayout extends FrameLayout {

    private int maxHeightPx = Integer.MAX_VALUE;

    public MaxHeightFrameLayout(Context context) {
        super(context);
    }

    public MaxHeightFrameLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public MaxHeightFrameLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setMaxHeight(int maxHeightPx) {
        if (maxHeightPx > 0 && this.maxHeightPx != maxHeightPx) {
            this.maxHeightPx = maxHeightPx;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (maxHeightPx > 0 && maxHeightPx < Integer.MAX_VALUE) {
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            if (mode == MeasureSpec.UNSPECIFIED) {
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST);
            } else if (size > maxHeightPx) {
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, mode);
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
}
