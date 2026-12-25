package app.openremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Status dot of a connection. {@link #pulse} sends a ring out of it: a press just went this way. */
final class LinkDot extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private int color = MainActivity.MUTED;
    private float wave = 1f;
    private ValueAnimator anim;

    private final Runnable rest = new Runnable() {
        @Override public void run() { wave = 1f; invalidate(); }
    };

    LinkDot(Context c) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void color(int c) {
        if (c == color) return;
        color = c;
        invalidate();
    }

    void pulse() {
        if (anim != null) anim.cancel();
        removeCallbacks(rest);
        if (!ValueAnimator.areAnimatorsEnabled()) {
            // Animations are off on this phone: a still ring for a moment says the same thing.
            wave = 0.55f;
            invalidate();
            postDelayed(rest, 220);
            return;
        }
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(420);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                wave = (float) a.getAnimatedValue();
                invalidate();
            }
        });
        anim.start();
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = 3.75f * dp, max = Math.min(cx, cy);
        p.setColor(color);
        if (wave < 1f) {
            p.setAlpha((int) (190 * (1f - wave)));
            c.drawCircle(cx, cy, r + (max - r) * wave, p);
        }
        p.setAlpha(255);
        c.drawCircle(cx, cy, r * (1f + 0.3f * (1f - wave)), p);
    }
}
