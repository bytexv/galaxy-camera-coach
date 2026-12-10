package dev.stillpoint.camera;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/** Display-normalized anchors share the exact crop, rotation and mirror of PreviewView. */
final class FramingOverlay extends View {
    static final int ACCENT = 0xffffc471;
    private static final long MOVE_MS = 110;
    // Allow the analyzer's slowest 1.6 s sampling interval plus one display delivery.
    private static final long FRESH_MS = 1800;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private Coach.Result result;
    private boolean guides = true, grid, reduceMotion, highContrast;
    private long moveStarted, lastReading, focusAt = -2000;
    private boolean moving;
    private float startX, startY, startTargetX, startTargetY;
    private float x, y, targetX, targetY, focusX, focusY;

    private final Runnable expire = new Runnable() {
        @Override public void run() {
            if (result == null) return;
            long remaining = FRESH_MS - (SystemClock.uptimeMillis() - lastReading);
            if (remaining > 0) {
                postDelayed(this, remaining);
            } else {
                clearTarget();
            }
        }
    };

    FramingOverlay(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        setWillNotDraw(false);
    }

    void update(Coach.Result next) {
        if (next == null || !next.hasTarget || !guides || !isShown()
                || !isAttachedToWindow() || getWindowVisibility() != VISIBLE) {
            clearTarget();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (result != null && now - lastReading >= FRESH_MS) clearTarget();
        boolean first = result == null;
        boolean sameFeature = !first && next.feature.equals(result.feature) && next.scene.equals(result.scene);
        boolean sameLock = !first && next.aligned == result.aligned;
        boolean sameCoordinates = !first && next.anchorX == result.anchorX && next.anchorY == result.anchorY
                && next.targetX == result.targetX && next.targetY == result.targetY;
        lastReading = now;
        if (first) postDelayed(expire, FRESH_MS);
        if (sameFeature && sameLock && sameCoordinates) {
            result = next;
            return;
        }
        if (!first) setPose(now);
        float jump = Math.max(Math.max(Math.abs(next.anchorX - x), Math.abs(next.anchorY - y)),
                Math.max(Math.abs(next.targetX - targetX), Math.abs(next.targetY - targetY)));
        moving = sameFeature && sameLock && jump < .15f && jump > .0015f
                && !reduceMotion && ValueAnimator.areAnimatorsEnabled();
        if (moving) {
            // An interrupted transition starts at its current drawn position.
            startX = x;
            startY = y;
            startTargetX = targetX;
            startTargetY = targetY;
            moveStarted = now;
        }
        result = next;
        if (!moving) setPose(now);
        invalidate();
    }

    void guides(boolean enabled, boolean showGrid) {
        if (guides == enabled && grid == showGrid) return;
        guides = enabled;
        grid = showGrid;
        if (!guides) clearTarget();
        invalidate();
    }

    void accessibility(boolean reduceMotion, boolean highContrast) {
        if (this.reduceMotion == reduceMotion && this.highContrast == highContrast) return;
        this.reduceMotion = reduceMotion;
        this.highContrast = highContrast;
        if (reduceMotion && result != null) {
            moving = false;
            setPose(SystemClock.uptimeMillis());
        }
        invalidate();
    }

    void focusRing(float x, float y) {
        focusX = x;
        focusY = y;
        focusAt = SystemClock.uptimeMillis();
        invalidate();
        postInvalidateDelayed(850);
    }

    private void clearTarget() {
        if (result == null) return;
        removeCallbacks(expire);
        result = null;
        moving = false;
        invalidate();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible) {
            clearTarget();
            focusAt = -2000;
        }
    }

    @Override protected void onDetachedFromWindow() {
        clearTarget();
        focusAt = -2000;
        super.onDetachedFromWindow();
    }

    private void setPose(long now) {
        if (moving) {
            float progress = Math.min(1, (now - moveStarted) / (float) MOVE_MS);
            if (progress < 1 && ValueAnimator.areAnimatorsEnabled()) {
                float ease = 1 - (1 - progress) * (1 - progress);
                x = startX + ease * (result.anchorX - startX);
                y = startY + ease * (result.anchorY - startY);
                targetX = startTargetX + ease * (result.targetX - startTargetX);
                targetY = startTargetY + ease * (result.targetY - startTargetY);
                return;
            }
            moving = false;
        }
        x = result.anchorX;
        y = result.anchorY;
        targetX = result.targetX;
        targetY = result.targetY;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (grid && highContrast) drawGrid(canvas, w, h, 0xce101010, 2.5f);
        if (grid) drawGrid(canvas, w, h, highContrast ? Color.WHITE : 0x65ffffff, highContrast ? 1.2f : .8f);

        long now = SystemClock.uptimeMillis();
        if (guides && result != null && now - lastReading < FRESH_MS) {
            setPose(now);
            drawTarget(canvas, w, h);
            if (moving) postInvalidateOnAnimation();
        }
        if (now - focusAt < 850) {
            stroke(0xda101010, highContrast ? 4.2f : 3f);
            canvas.drawCircle(focusX, focusY, 18*density, line);
            stroke(Color.WHITE, highContrast ? 2.2f : 1.3f);
            canvas.drawCircle(focusX, focusY, 18*density, line);
        }
    }

    private void drawGrid(Canvas canvas, float w, float h, int color, float weight) {
        stroke(color, weight);
        for (int i = 1; i <= 2; i++) {
            canvas.drawLine(w*i/3f, 0, w*i/3f, h, line);
            canvas.drawLine(0, h*i/3f, w, h*i/3f, line);
        }
    }

    private void drawTarget(Canvas canvas, float w, float h) {
        float ax = x*w, ay = y*h, tx = targetX*w, ty = targetY*h;
        float r = Math.min(30*density, Math.min(w,h)*.072f);
        float extra = highContrast ? 1 : 0;
        for (int pass = 0; pass < 2; pass++) {
            boolean shadow = pass == 0;
            if (!result.aligned) {
                float dx = tx-ax, dy = ty-ay;
                double distance = Math.hypot(dx,dy);
                if (distance > r + 12*density) {
                    float nx = (float)(dx/distance), ny = (float)(dy/distance);
                    float endX = tx - nx*(r+3*density), endY = ty - ny*(r+3*density);
                    stroke(shadow ? 0xcc0a0a0a : highContrast ? Color.WHITE : 0xbcffffff,
                            (shadow ? 3f : 1.1f) + extra);
                    canvas.drawLine(ax+nx*9*density, ay+ny*9*density, endX, endY, line);
                }
                stroke(shadow ? 0xe60a0a0a : Color.WHITE, (shadow ? 4f : 1.8f) + extra);
                canvas.drawCircle(ax, ay, 5*density, line);
            }
            stroke(shadow ? 0xeb0a0a0a : highContrast ? 0xffffd99d : ACCENT,
                    (shadow ? 4.5f : 2.2f) + extra);
            corners(canvas, tx, ty, r);
            if (result.aligned) {
                canvas.drawLine(tx-6*density,ty,tx-2*density,ty+4*density,line);
                canvas.drawLine(tx-2*density,ty+4*density,tx+6*density,ty-5*density,line);
            }
        }
    }

    private void stroke(int color, float widthDp) {
        line.setColor(color);
        line.setStrokeWidth(widthDp*density);
    }

    private void corners(Canvas c, float x, float y, float r) {
        for (int a=-1; a<=1; a+=2) for (int b=-1; b<=1; b+=2) {
            float cx = x+a*r, cy = y+b*r;
            c.drawLine(cx,cy,cx-a*r*.38f,cy,line);
            c.drawLine(cx,cy,cx,cy-b*r*.38f,line);
        }
    }
}
