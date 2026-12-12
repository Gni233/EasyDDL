package app.easyddl.android;

import android.content.Context;
import android.view.ViewGroup;

/** Short, independent actions wrap at button boundaries, including with large system text. */
final class IntakeChoices extends ViewGroup {
    private final int gap;
    private final boolean alignEnd;

    IntakeChoices(Context context, int gap, boolean alignEnd) {
        super(context);
        this.gap = gap;
        this.alignEnd = alignEnd;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int available = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                ? Integer.MAX_VALUE : MeasureSpec.getSize(widthSpec);
        int limit = available == Integer.MAX_VALUE ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                : MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST);
        int x = 0, y = 0, rowHeight = 0, widest = 0;
        for (int i = 0; i < getChildCount(); i++) {
            var child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            child.measure(limit, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            if (x > 0 && x + gap + child.getMeasuredWidth() > available) {
                y += rowHeight + gap;
                x = rowHeight = 0;
            }
            x += (x == 0 ? 0 : gap) + child.getMeasuredWidth();
            rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
            widest = Math.max(x, widest);
        }
        setMeasuredDimension(resolveSize(widest, widthSpec), resolveSize(y + rowHeight, heightSpec));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int y = 0;
        for (int start = 0; start < getChildCount();) {
            int end = start, used = 0, height = 0;
            while (end < getChildCount()) {
                var child = getChildAt(end);
                if (child.getVisibility() != GONE) {
                    int add = (used == 0 ? 0 : gap) + child.getMeasuredWidth();
                    if (used > 0 && used + add > width) break;
                    used += add;
                    height = Math.max(height, child.getMeasuredHeight());
                }
                end++;
            }
            int offset = alignEnd ? width - used : 0;
            for (int i = start; i < end; i++) {
                var child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int w = child.getMeasuredWidth(), h = child.getMeasuredHeight();
                int x = rtl ? width - offset - w : offset, line = y + (height - h) / 2;
                child.layout(x, line, x + w, line + h);
                offset += w + gap;
            }
            y += height + gap;
            start = end;
        }
    }
}
