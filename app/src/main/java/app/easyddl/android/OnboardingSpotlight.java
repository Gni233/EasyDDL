package app.easyddl.android;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.*;
import android.widget.*;
import app.easyddl.core.GuideLight;
import app.easyddl.core.SpotlightGeometry;
import app.easyddl.core.SpotlightGeometry.Rect;
import java.util.function.Supplier;

/** Full-window spotlight. The veil is decorative. Only the actual controls take input. */
final class OnboardingSpotlight extends FrameLayout {
    interface Callbacks {
        void back();
        void skip();
        void primary();
        void demo();
        void connect();
        void beforeTarget();
    }
    private final Paper ui;
    private final Callbacks callbacks;
    private final View underlay;
    private final LinearLayout card, stageActions;
    private final TextView title, body, explanation;
    private final Button back, skip, primary, connect, demo;
    private final View mark;
    private boolean sideSkip;
    private final ScrollView welcome;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF screen = new RectF();
    private final float[] stops = GuideLight.stops();
    private final int[] colors;
    private final float density;
    private final Matrix scale = new Matrix();
    private static final int MASK_RADIUS = 240;
    private BitmapShader veil;
    private View target;
    private Supplier<Rect> rectSupplier;
    private Rect hit;
    private boolean first, replay, armed;
    private float progress=1;
    private ValueAnimator animation;
    private int safeLeft, safeRight, safeTop, safeBottom;
    private Bitmap background;
    private int originalAccessibility;
    private int originalFocusability;

    OnboardingSpotlight(Context context, Paper ui, View underlay, Callbacks callbacks) {
        super(context);
        this.ui=ui;
        this.callbacks=callbacks;
        this.underlay=underlay;
        density=getResources().getDisplayMetrics().density;
        colors=GuideLight.colors(Color.red(ui.colors.paper()) < 128);
        int base=ui.colors.paper();
        setWillNotDraw(false);
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);

        card=ui.column();
        card.setPadding(ui.dp(18),ui.dp(16),ui.dp(18),ui.dp(12));
        card.setBackground(ui.shape(ui.colors.surface(),ui.colors.surface(),14));
        card.setElevation(ui.dp(4));
        title=ui.text("",16,ui.colors.ink(),true);
        body=ui.text("",14,ui.colors.body(),false);
        ui.heading(title);
        ui.add(card,title,0);
        ui.add(card,body,8);
        back=ui.quietButton("上一步",callbacks::back);
        softenPrevious(back);
        primary=ui.button("继续",true,callbacks::primary);
        stageActions=ui.row();
        stageActions.setGravity(Gravity.END);
        for (var button : new Button[]{back, primary}) {
            button.setSingleLine(false);
            stageActions.addView(button,new LinearLayout.LayoutParams(-2,-2));
        }
        ui.add(card,stageActions,12);
        addView(card);

        welcome=new ScrollView(context);
        welcome.setVerticalScrollBarEnabled(false);
        welcome.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        var center=ui.column();
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        mark=new View(context) {
            final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                c.save();
                c.scale(density,density);
                ink.setStrokeWidth(1.5f);
                ink.setStrokeCap(Paint.Cap.ROUND);
                ink.setColor(ui.colors.muted());
                c.drawLine(12,24,98,24,ink);
                for(int i=0;i<3;i++) {
                    float x=12 + i*43, y=i==0?10:i==1?40:6;
                    ink.setColor(ui.colors.ink());
                    c.drawLine(x,y,x,24,ink);
                    c.drawLine(x,y,x+12,y,ink);
                    if(i==2) ink.setColor(0xffffda24);
                    c.drawCircle(x,24,i==2?5:3,ink);
                }
                c.restore();
            }
        };
        center.addView(mark,ui.dp(122),ui.dp(48));
        var heading=ui.text(GuideLight.HEADING,24,ui.colors.ink(),true);
        ui.heading(heading);
        heading.setGravity(Gravity.CENTER);
        ui.add(center,heading,16);
        explanation=ui.text(GuideLight.EXPLANATION,14,ui.colors.body(),false);
        explanation.setGravity(Gravity.CENTER);
        if (android.os.Build.VERSION.SDK_INT >= 29)
            explanation.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        ui.add(center,explanation,7);
        connect=ui.button(GuideLight.CONNECT,true,()->{
            if(replay) callbacks.primary();
            else {
                callbacks.beforeTarget();
                callbacks.connect();
            }
        });
        connect.setPadding(ui.dp(26),ui.dp(8),ui.dp(26),ui.dp(8));
        var action=new LinearLayout.LayoutParams(-2,-2);
        action.topMargin=ui.dp(23);
        center.addView(connect,action);
        demo=ui.quietButton(GuideLight.DEMO,callbacks::demo);
        center.addView(demo,new LinearLayout.LayoutParams(-2,-2));
        welcome.addView(center,new ScrollView.LayoutParams(-1,-2));
        addView(welcome);
        skip=ui.quietButton(GuideLight.SKIP,callbacks::skip);
        skip.setTextColor(Color.red(base)<128?0xffeeeeee:0xff111111);
        skip.setTextSize(13);
        addView(skip);
    }

    private void softenPrevious(Button previous) {
        // Keep the existing 48dp control and its callback; only soften its stage-card chrome.
        var colors = ui.colors;
        previous.setTextColor(colors.muted());
        var background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused},
                ui.shape(colors.surface(), colors.muted(), 10));
        background.addState(new int[0], ui.shape(colors.surface(), colors.edge(), 10));
        var ripple = ColorStateList.valueOf((colors.muted() & 0x00ffffff) | 0x25000000);
        int start = previous.getPaddingStart(), top = previous.getPaddingTop();
        int end = previous.getPaddingEnd(), bottom = previous.getPaddingBottom();
        previous.setBackground(new RippleDrawable(ripple, background, ui.shape(Color.WHITE, Color.WHITE, 10)));
        previous.setPaddingRelative(start, top, end, bottom);
    }

    void setSafeInsets(int left,int top,int right,int bottom) {
        safeLeft=left; safeTop=top; safeRight=right; safeBottom=bottom;
        remeasure();
    }

    void welcome(String label,boolean replay) {
        first=true;
        this.replay=replay;
        target=null;
        rectSupplier=null;
        connect.setText(replay?"下一步":label);
        demo.setVisibility(replay?GONE:VISIBLE);
        skip.setVisibility(VISIBLE);
        configure(GuideLight.HEADING);
    }

    void stage(String heading,String copy,View target,Supplier<Rect> rect,boolean showBack,String label) {
        first=false;
        this.target=target;
        rectSupplier=rect;
        title.setText(heading);
        body.setText(copy);
        back.setVisibility(showBack?VISIBLE:GONE);
        primary.setVisibility(label==null?GONE:VISIBLE);
        primary.setText(label);
        skip.setVisibility("完成".equals(label)?GONE:VISIBLE);
        configure(heading);
    }

    private void configure(String heading) {
        veil=null;
        hit=null;
        armed=false;
        background=null;
        card.setVisibility(first?GONE:VISIBLE);
        welcome.setVisibility(first?VISIBLE:GONE);
        // The underlying activity is hidden from TalkBack while the guide is up.
        // Expose the same operation on the spotlight for keyboard and screen readers.
        boolean actionable = !first && target instanceof Button;
        setFocusable(actionable);
        setImportantForAccessibility(actionable ? IMPORTANT_FOR_ACCESSIBILITY_YES : IMPORTANT_FOR_ACCESSIBILITY_NO);
        setContentDescription(actionable ? ((Button) target).getText() : null);
        if(android.os.Build.VERSION.SDK_INT>=28) setAccessibilityPaneTitle(heading);
        remeasure();
    }

    void setTarget(View view) {
        if (!first) { target=view; rectSupplier=null; }
        remeasure();
    }

    void remeasure() { requestLayout(); invalidate(); }

    void start() {
        if(getVisibility()!=VISIBLE) {
            originalAccessibility=underlay.getImportantForAccessibility();
            underlay.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (underlay instanceof ViewGroup group) {
                originalFocusability=group.getDescendantFocusability();
                group.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
                group.clearFocus();
            }
        }
        setVisibility(VISIBLE);
        if (!isInTouchMode()) {
            if (first) connect.requestFocus();
            else if (isFocusable()) requestFocus();
            else if (primary.getVisibility()==VISIBLE) primary.requestFocus();
        }
        if(animation!=null) animation.cancel();
        progress=1f;
        if(ui.style.motion() && ValueAnimator.areAnimatorsEnabled()) {
            progress=0f;
            animation=ValueAnimator.ofFloat(0,1).setDuration(first?GuideLight.ENTRY_MS:220);
            animation.setInterpolator(new android.view.animation.LinearInterpolator());
            animation.addUpdateListener(a->{progress=(float)a.getAnimatedValue();invalidate();});
            animation.start();
        }
        remeasure();
    }

    void resume(){start();}

    void pause() {
        if(animation!=null) animation.cancel();
        if(getVisibility()==VISIBLE) {
            underlay.setImportantForAccessibility(originalAccessibility);
            if (underlay instanceof ViewGroup group) group.setDescendantFocusability(originalFocusability);
        }
        setVisibility(GONE);
        background=null;
        veil=null;
        armed=false;
    }

    void dispose(){
        pause();
        if(getParent() instanceof ViewGroup parent) parent.removeView(this);
    }

    private Rect targetRect() {
        if(rectSupplier!=null) return rectSupplier.get();
        if(target==null || !target.isShown()) return null;
        var bounds=new android.graphics.Rect();
        if(!target.getGlobalVisibleRect(bounds)) return null;
        int[] origin=new int[2];
        getLocationOnScreen(origin);
        return new Rect(bounds.left-origin[0],bounds.top-origin[1],bounds.width(),bounds.height());
    }

    private void adaptStageActions(int cardWidth) {
        int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        if (back.getVisibility() == VISIBLE) back.measure(unspecified, unspecified);
        if (primary.getVisibility() == VISIBLE) primary.measure(unspecified, unspecified);
        int backWidth = back.getVisibility() == VISIBLE ? back.getMeasuredWidth() : 0;
        int primaryWidth = primary.getVisibility() == VISIBLE ? primary.getMeasuredWidth() : 0;
        int gap = ui.dp(8);
        int usable = cardWidth - card.getPaddingLeft() - card.getPaddingRight();
        boolean stacked = SpotlightCardActions.stack(usable, backWidth, primaryWidth, gap);
        stageActions.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        var primaryParams = (LinearLayout.LayoutParams) primary.getLayoutParams();
        // Both buttons stay the original views and retain order and callbacks.
        if (stacked) {
            primaryParams.setMarginStart(0);
            primaryParams.topMargin = backWidth > 0 && primaryWidth > 0 ? ui.dp(4) : 0;
        } else {
            primaryParams.topMargin = 0;
            primaryParams.setMarginStart(backWidth > 0 && primaryWidth > 0 ? gap : 0);
        }
    }

    @Override protected void onMeasure(int ws, int hs) {
        int w=MeasureSpec.getSize(ws), h=MeasureSpec.getSize(hs);
        int available=Math.max(1,w-safeLeft-safeRight-ui.dp(28));
        int space=Math.max(1,h-safeTop-safeBottom-ui.dp(12));
        skip.measure(MeasureSpec.makeMeasureSpec(available,MeasureSpec.AT_MOST),MeasureSpec.makeMeasureSpec(space,MeasureSpec.AT_MOST));
        int width=MeasureSpec.makeMeasureSpec(Math.min(ui.dp(360),available),MeasureSpec.EXACTLY);
        String copy=GuideLight.EXPLANATION;
        if(explanation.getPaint().measureText(copy)>MeasureSpec.getSize(width))
            copy=copy.replace("本学期","\n本学期");
        if(!copy.contentEquals(explanation.getText())) explanation.setText(copy);
        sideSkip=available>=MeasureSpec.getSize(width)+2*skip.getMeasuredWidth();
        int centerHeight=Math.max(1,space-(sideSkip?0:skip.getMeasuredHeight()));
        mark.setVisibility(centerHeight < ui.dp(244) ? GONE : VISIBLE);
        welcome.measure(width,MeasureSpec.makeMeasureSpec(centerHeight,MeasureSpec.AT_MOST));
        if (!first) adaptStageActions(MeasureSpec.getSize(width));
        card.measure(width,MeasureSpec.makeMeasureSpec(space,MeasureSpec.AT_MOST));
        setMeasuredDimension(w,h);
    }

    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom) {
        int w=right-left,h=bottom-top;
        if(changed) background=null;
        int x=w-safeRight-ui.dp(12)-skip.getMeasuredWidth(),y=safeTop+ui.dp(5);
        if(first && h-safeTop-safeBottom > welcome.getMeasuredHeight()+ui.dp(236))
            y=h-safeBottom-ui.dp(68)-skip.getMeasuredHeight();
        skip.layout(x,y,x+skip.getMeasuredWidth(),y+skip.getMeasuredHeight());
        if(first) {
            x=(w+safeLeft-safeRight-welcome.getMeasuredWidth())/2;
            y=(h+safeTop-safeBottom-welcome.getMeasuredHeight())/2;
            if(!sideSkip && skip.getTop() < h/2) y=Math.max(skip.getBottom(),y);
            welcome.layout(x,y,x+welcome.getMeasuredWidth(),y+welcome.getMeasuredHeight());
            return;
        }
        Rect next=targetRect();
        if(!java.util.Objects.equals(next,hit)) background=null;
        hit=next;
        Rect anchor=hit!=null?hit:new Rect(w/2,h/2,1,1);
        Rect safe=new Rect(safeLeft+ui.dp(12),safeTop+ui.dp(12),
                w-safeLeft-safeRight-ui.dp(24),h-safeTop-safeBottom-ui.dp(24));
        var box=SpotlightGeometry.place(anchor,w,h,safe,card.getMeasuredWidth(),card.getMeasuredHeight()).card();
        card.layout(box.x(),box.y(),box.right(),box.bottom());
        Rect skipArea=new Rect(skip.getLeft(),skip.getTop(),skip.getWidth(),skip.getHeight());
        if(skipArea.intersects(box)||skipArea.intersects(anchor)){
            y=h-safeBottom-ui.dp(6)-skip.getHeight();
            skip.layout(x,y,x+skip.getMeasuredWidth(),y+skip.getMeasuredHeight());
        }
    }

    // Bake the feathering once. During the animation only the bitmap transform changes.
    private BitmapShader makeVeil() {
        int r=MASK_RADIUS, base=ui.colors.paper();
        var image=Bitmap.createBitmap(2*r,2*r,Bitmap.Config.ARGB_8888);
        var mask=new Canvas(image);
        if(first) {
            paint.setShader(new RadialGradient(r,r,r,new int[]{base,base,base & 0xffffff},
                    new float[]{0f,.56f,1f},Shader.TileMode.CLAMP));
            mask.drawPaint(paint);
        }
        paint.setShader(new RadialGradient(r,r,r,colors,stops,Shader.TileMode.CLAMP));
        mask.drawPaint(paint);
        paint.setShader(null);
        return new BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
    }

    private void tint(Canvas c,float x,float y,float radius){
        if(veil==null) veil=makeVeil();
        scale.setScale(radius/MASK_RADIUS,radius/MASK_RADIUS);
        scale.postTranslate(x-radius,y-radius);
        veil.setLocalMatrix(scale);
        paint.setShader(veil);
        c.drawRect(screen,paint);
        paint.setShader(null);
    }

    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        int w=getWidth(),h=getHeight();
        if(w<1||h<1) return;
        screen.set(0,0,w,h);
        float x=(w+safeLeft-safeRight)*.5f,y=(h+safeTop-safeBottom)*.5f;
        if(first) {
            if(background==null && underlay.getWidth()>0 && underlay.getHeight()>0) {
                // Sample just the activity content, once. No screen capture or stored images.
                background=Bitmap.createBitmap(Math.max(1,w/ui.dp(9)),Math.max(1,h/ui.dp(9)),Bitmap.Config.ARGB_8888);
                var small=new Canvas(background);
                small.drawColor(ui.colors.paper());
                small.scale((float)background.getWidth()/w,(float)background.getHeight()/h);
                try { underlay.draw(small); }
                catch (IllegalArgumentException | IllegalStateException hardwareContent) {
                    // A GPU-only attachment cannot be sampled into a software bitmap.
                    small.drawColor(ui.colors.paper());
                }
            }
            if(background!=null) canvas.drawBitmap(background,null,screen,paint);
            float radius=density*GuideLight.opening(w/density,h/density,progress);
            tint(canvas,x,y,radius);
        } else if(hit!=null) {
            float radius=density*GuideLight.target(hit.width()/density,hit.height()/density);
            tint(canvas,hit.centerX(),hit.centerY(),radius*(1.22f-.22f*progress));
        } else canvas.drawColor(colors[colors.length-1]);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        boolean inside=!first && hit!=null && hit.contains((int)event.getX(),(int)event.getY());
        if(action==MotionEvent.ACTION_DOWN) armed=inside;
        if(action==MotionEvent.ACTION_CANCEL||!inside) armed=false;
        if(action==MotionEvent.ACTION_UP && armed) {
            armed=false;
            performClick();
        }
        return true;
    }

    @Override public boolean performClick() {
        if(first || target==null || !target.isShown() || !target.isEnabled() || !target.isClickable())
            return super.performClick();
        View action=target;
        callbacks.beforeTarget();
        return action.performClick();
    }
}
