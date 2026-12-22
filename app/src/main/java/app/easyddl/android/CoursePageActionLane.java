package app.easyddl.android;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;

import java.util.function.IntSupplier;

/** Keeps course title/error text readable without hiding or shrinking its action. */
final class CoursePageActionLane extends LinearLayout {
    private final View content;
    private final View action;
    private final int gap;
    private final IntSupplier contentMinimum;

    CoursePageActionLane(Context context, View content, View action, int gap, IntSupplier contentMinimum) {
        super(context);
        this.content = content;
        this.action = action;
        this.gap = gap;
        this.contentMinimum = contentMinimum;
        setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
        addView(content, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        if (action != null) addView(action, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    static int naturalWidth(View view) {
        int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        view.measure(unspecified, unspecified);
        return view.getMeasuredWidth();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = Math.max(0, MeasureSpec.getSize(widthSpec) - getPaddingStart() - getPaddingEnd());
        boolean stack = action != null && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                && CoursePageLayout.stackAction(width, contentMinimum.getAsInt(), naturalWidth(action), gap);

        setOrientation(stack ? VERTICAL : HORIZONTAL);
        var textParams = (LayoutParams) content.getLayoutParams();
        textParams.width = stack ? LayoutParams.MATCH_PARENT : 0;
        textParams.weight = stack ? 0 : 1;
        if (action != null) {
            var actionParams = (LayoutParams) action.getLayoutParams();
            actionParams.setMarginStart(stack ? 0 : gap);
            actionParams.topMargin = stack ? gap : 0;
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
