package app.easyddl.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import app.easyddl.core.InterfaceStyle;
import app.easyddl.core.PaperColors;

final class AppearancePreview extends View {
    private final InterfaceStyle style;
    private final PaperColors.Palette colors;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    AppearancePreview(Context context, InterfaceStyle style, PaperColors.Palette base) {
        super(context);
        this.style = style;
        colors = style.palette(base);
        setBackgroundColor(colors.paper());
        setContentDescription("外观布局示意");
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                style.font(12), getResources().getDisplayMetrics()));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float radius = style.radius(5) * getResources().getDisplayMetrics().density;
        for (var block : style.sample(false)) {
            float left = block.x() * getWidth();
            float top = block.y() * getHeight();
            float width = block.width() * getWidth();
            float height = block.height() * getHeight();
            boolean navigation = block.role().equals("导航");
            paint.setColor(navigation ? colors.accent() : colors.selected());
            canvas.drawRoundRect(left, top, left + width, top + height, radius, radius, paint);
            paint.setColor(navigation ? colors.onAccent() : colors.ink());
            if (paint.measureText(block.role()) <= width && paint.descent() - paint.ascent() <= height) {
                canvas.drawText(block.role(), left + width / 2, top + height / 2 - (paint.ascent() + paint.descent()) / 2, paint);
            }
        }
    }
}
