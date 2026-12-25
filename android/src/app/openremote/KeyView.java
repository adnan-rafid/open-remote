package app.openremote;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * One remote key: rounded, circular or pill background with an icon, a label, or both.
 * A key can require a hold (Power): a ring fills while held and the key fires when full.
 */
final class KeyView extends View {
    static final int NO_IR = -2;
    private static final int ROUND = 0, CIRCLE = 1, PILL = 2;

    private final KeyHost act;
    private final int cmd;
    private final boolean repeats;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint overlay = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private int shape = ROUND;
    private int icon = Icons.NONE;
    private String label;
    private float iconScale = -1f;
    private float textSp = -1f;
    private Runnable tap;

    private int fg = MainActivity.TEXT;
    private boolean outline, inline;
    private HoldListener holdListener;

    /** Hold progress for a hold-to-fire key, so the screen can show it away from the finger. */
    interface HoldListener {
        void onHold(float progress);
        void onHoldEnd(boolean fired);
    }

    private long holdMs;
    private float holdProgress;
    private ValueAnimator holdAnim;
    private boolean holdFired;

    int cmd() { return cmd; }

    KeyView(KeyHost act, int cmd, boolean repeats) {
        super(act.ctx());
        this.act = act;
        this.cmd = cmd;
        this.repeats = repeats;
        bg.setColor(MainActivity.SURFACE_HI);
        text.setColor(MainActivity.TEXT);
        text.setTypeface(MainActivity.MEDIUM);
        text.setTextAlign(Paint.Align.CENTER);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.ROUND);
        ring.setColor(0xFFFFFFFF);
        overlay.setColor(0x24FFFFFF);
        setClickable(true);
    }

    KeyView icon(int type) { icon = type; invalidate(); return this; }
    KeyView label(String l) { label = l; setContentDescription(l); invalidate(); return this; }
    KeyView color(int c) { bg.setColor(c); invalidate(); return this; }
    KeyView circle() { shape = CIRCLE; return this; }
    KeyView pill() { shape = PILL; return this; }
    KeyView iconSize(float fractionOfKey) { iconScale = fractionOfKey; return this; }
    KeyView textSize(float sp) { textSp = sp; invalidate(); return this; }
    KeyView onTap(Runnable r) { tap = r; return this; }
    /** Fires only after a full hold (ms > 0); 0 = an ordinary key. */
    KeyView holdToFire(long ms) { holdMs = ms; holdAction = null; return this; }
    /** Tap = the key's command at once; hold for ms = holdAction instead (power menu). */
    KeyView tapOrHold(long ms, Runnable holdAction) { holdMs = ms; this.holdAction = holdAction; return this; }
    private Runnable holdAction;
    /** Icon and label colour. */
    KeyView fg(int c) { fg = c; text.setColor(c); invalidate(); return this; }
    /** Draw a 1.5 dp outline in the foreground colour instead of a filled background. */
    KeyView outline(boolean on) { outline = on; invalidate(); return this; }
    /** Icon left of the label on one line (bottom bar, wide keys). */
    KeyView inline() { inline = true; return this; }
    KeyView onHold(HoldListener l) { holdListener = l; return this; }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
        float dens = getResources().getDisplayMetrics().density;
        float box;
        if (shape == CIRCLE) {
            float r = Math.min(w, h) / 2f;
            c.drawCircle(cx, cy, r, bg);
            if (isPressed()) c.drawCircle(cx, cy, r, overlay);
            if (holdMs > 0) {
                // Hold keys always show a faint track, so it reads as "fill this ring".
                float sw = 3.5f * dens;
                ring.setStrokeWidth(sw);
                rect.set(cx - r + sw, cy - r + sw, cx + r - sw, cy + r - sw);
                ring.setAlpha(70);
                c.drawArc(rect, 0, 360, false, ring);
                if (holdProgress > 0f) {
                    ring.setAlpha(255);
                    c.drawArc(rect, -90, 360 * holdProgress, false, ring);
                }
            }
            box = r * 2f;
        } else {
            float rad = shape == PILL ? h / 2f : Math.min(16 * dens, h / 2f);
            if (outline) {
                float sw = 1.5f * dens;
                rect.set(sw / 2, sw / 2, w - sw / 2, h - sw / 2);
                Paint o = new Paint(Paint.ANTI_ALIAS_FLAG);
                o.setStyle(Paint.Style.STROKE);
                o.setStrokeWidth(sw);
                o.setColor(fg);
                o.setAlpha(150);
                c.drawRoundRect(rect, rad, rad, o);
                rect.set(0, 0, w, h);
            } else {
                rect.set(0, 0, w, h);
                c.drawRoundRect(rect, rad, rad, bg);
            }
            if (isPressed()) c.drawRoundRect(rect, rad, rad, overlay);
            box = Math.min(w, h);
        }

        boolean both = icon != Icons.NONE && label != null;
        if (both && inline) {
            float is = Math.min(22 * dens, box * 0.42f);
            float ts = (textSp > 0 ? textSp : 14f) * getResources().getDisplayMetrics().scaledDensity;
            text.setTextSize(ts);
            text.setAlpha(255);
            float gap = 8 * dens;
            float tw = text.measureText(label);
            float left = cx - (is + gap + tw) / 2f;
            Icons.draw(c, icon, left + is / 2f, cy, is, fg);
            Paint.FontMetrics fm = text.getFontMetrics();
            text.setTextAlign(Paint.Align.LEFT);
            c.drawText(label, left + is + gap, cy - (fm.ascent + fm.descent) / 2f, text);
            text.setTextAlign(Paint.Align.CENTER);
        } else if (both) {
            float is = iconScale > 0 ? box * iconScale : Math.min(22 * dens, box * 0.34f);
            float ts = (textSp > 0 ? textSp : 11.5f) * getResources().getDisplayMetrics().scaledDensity;
            text.setTextSize(ts);
            text.setAlpha(205);
            float gap = 5 * dens;
            Paint.FontMetrics fm = text.getFontMetrics();
            float th = fm.descent - fm.ascent;
            float top = cy - (is + gap + th) / 2f;
            Icons.draw(c, icon, cx, top + is / 2f, is, fg);
            c.drawText(label, cx, top + is + gap - fm.ascent, text);
        } else if (icon != Icons.NONE) {
            float is = box * (iconScale > 0 ? iconScale : 0.40f);
            Icons.draw(c, icon, cx, cy, is, fg);
        } else if (label != null) {
            text.setTextSize((textSp > 0 ? textSp : 13f) * getResources().getDisplayMetrics().scaledDensity);
            text.setAlpha(255);
            Paint.FontMetrics fm = text.getFontMetrics();
            c.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f, text);
        }
    }

    private void startHold() {
        holdFired = false;
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        holdAnim = ValueAnimator.ofFloat(0f, 1f);
        holdAnim.setDuration(holdMs);
        holdAnim.setInterpolator(new LinearInterpolator());
        holdAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                float p = (float) a.getAnimatedValue();
                // small ticks at one and two thirds, so the hand feels how far along it is
                if ((holdProgress < 1f / 3 && p >= 1f / 3) || (holdProgress < 2f / 3 && p >= 2f / 3)) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                holdProgress = p;
                if (holdListener != null) holdListener.onHold(p);
                invalidate();
            }
        });
        holdAnim.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;
            @Override public void onAnimationCancel(Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(Animator a) {
                if (cancelled) return;
                holdFired = true;
                if (holdListener != null) holdListener.onHoldEnd(true);
                if (holdAction != null) holdAction.run();
                else act.press(KeyView.this, cmd, false);
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        });
        holdAnim.start();
    }

    private void endHold() {
        if (holdAnim != null) holdAnim.cancel();
        holdAnim = null;
        if (!holdFired && holdListener != null) holdListener.onHoldEnd(false);
        if (holdFired || holdAction != null) {
            holdProgress = 0f;
            invalidate();
            if (!holdFired) act.press(this, cmd, false);   // tap-or-hold key let go early: a tap
            return;
        }
        // Let go too early: the ring runs back, the key shakes, and the hint says what to do.
        act.hint("Hold until the ring is full to switch the TV on or off");
        ValueAnimator back = ValueAnimator.ofFloat(holdProgress, 0f);
        back.setDuration(220);
        back.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                holdProgress = (float) a.getAnimatedValue();
                invalidate();
            }
        });
        back.start();
        float d = 5 * getResources().getDisplayMetrics().density;
        ObjectAnimator shake = ObjectAnimator.ofFloat(this, "translationX", 0, -d, d, -d * 0.6f, d * 0.6f, 0);
        shake.setDuration(320);
        shake.start();
    }

    /** One quick sweep of the ring, to show new users what the key does. */
    void demoHold() {
        if (holdMs <= 0) return;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f, 0f);
        a.setDuration(1100);
        a.setStartDelay(500);
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator v) {
                holdProgress = (float) v.getAnimatedValue();
                invalidate();
            }
        });
        a.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                setPressed(true);
                animate().scaleX(0.94f).scaleY(0.94f).setDuration(70).start();
                if (holdMs > 0) startHold();
                else if (cmd >= 0) act.press(this, cmd, repeats);
                else performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                return true;
            case MotionEvent.ACTION_UP:
                if (cmd == NO_IR && tap != null
                        && e.getX() >= 0 && e.getX() <= getWidth() && e.getY() >= 0 && e.getY() <= getHeight()) {
                    tap.run();
                }
                // fall through
            case MotionEvent.ACTION_CANCEL:
                setPressed(false);
                animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                if (holdMs > 0) endHold();
                act.release();
                return true;
            default:
                return true;
        }
    }
}
