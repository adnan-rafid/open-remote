package app.openremote;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Touchpad that moves the TV's pointer: drag moves, tap = left click, long press = right
 * click, and the strip on the right edge scrolls.
 */
final class MousePadView extends View {
    // One pointer count per phone pixel, no acceleration of our own (the TV adds its pointer acceleration), fractions carried over,
    // movement starts after 3 dp, one wheel step per 24 phone pixels. The speed chip scales it.
    private static final float START_DP = 3f, TAP_DP = 8f, WHEEL_PX = 24f;
    private static final long LONG_MS = 550, TAP_MS = 300;

    private final KeyHost act;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float dp, slop, stripW, wheelStep;

    private float lastX, lastY, downX, downY, restX, restY, wheelAcc;
    private long lastT;
    /** User speed factor 0.3-3.0 (1.0 = one count per pixel), from the speed chip; one per device. */
    static final String PREF_SPEED = "mouse_gain";
    static final float DEFAULT_SPEED = 1.0f;

    static String speedKey(Device d) { return PREF_SPEED + "_" + d.id; }

    static float speed(Sender s) { return s.prefs().getFloat(speedKey(s.device()), DEFAULT_SPEED); }
    private boolean moved, far, inStrip, longFired, dragging, twoFinger;
    private long downT;
    // Hold: the left button goes down at the buzz and stays down until the finger lifts, so
    // keeping still = long click and moving = drag. Two-finger tap = right click.
    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            if (far || inStrip || twoFinger) return;
            longFired = dragging = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            act.mouse(0, 0, 0, 3);
        }
    };

    MousePadView(KeyHost act) {
        super(act.ctx());
        this.act = act;
        dp = getResources().getDisplayMetrics().density;
        slop = START_DP * dp;
        stripW = 54 * dp;
        wheelStep = WHEEL_PX;
        fill.setColor(MainActivity.SURFACE);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.2f * dp);
        stroke.setColor(MainActivity.LINE);
        text.setColor(MainActivity.MUTED);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(13f * dp);
        text.setTypeface(android.graphics.Typeface.DEFAULT);
        setContentDescription("Touchpad: drag to move the pointer, tap to click, two-finger tap for right click, hold for long click, hold then move to drag, right edge scrolls");
    }

    /** Drawn inside the touchpad card (the card has the background): hint in the middle, scroll strip at right. */
    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        // scroll strip: its own tinted track so it reads as a separate control
        float m = 8 * dp, sl = w - stripW + 4 * dp;
        r.set(sl, m, w - m, h - m);
        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setColor(0xFF22262F);
        c.drawRoundRect(r, 14 * dp, 14 * dp, track);
        float sx = (sl + w - m) / 2f;
        Paint chev = new Paint(Paint.ANTI_ALIAS_FLAG);
        chev.setStyle(Paint.Style.STROKE);
        chev.setColor(MainActivity.MUTED);
        chev.setStrokeWidth(2 * dp);
        chev.setStrokeCap(Paint.Cap.ROUND);
        float cs = 6 * dp, top = m + 22 * dp, bot = h - m - 22 * dp;
        c.drawLine(sx - cs, top + cs / 2, sx, top - cs / 2, chev);
        c.drawLine(sx, top - cs / 2, sx + cs, top + cs / 2, chev);
        c.drawLine(sx - cs, bot - cs / 2, sx, bot + cs / 2, chev);
        c.drawLine(sx, bot + cs / 2, sx + cs, bot - cs / 2, chev);
        Paint lbl = new Paint(text);
        lbl.setTextSize(11 * dp);
        lbl.setColor(0xFF6A7180);
        c.save();
        c.rotate(90, sx, h / 2f);
        c.drawText("scroll", sx, h / 2f + 4 * dp, lbl);
        c.restore();
        // hint
        float cx = (w - stripW) / 2f;
        Icons.draw(c, Icons.MOUSE, cx, h / 2f - 40 * dp, 34 * dp, 0xFF6A7180);
        float ly = h / 2f + 4 * dp;
        for (String line : new String[]{"Drag to move the pointer", "Tap to click", "Two-finger tap: right click", "Hold: long click, move to drag"}) {
            c.drawText(line, cx, ly, text);
            ly += 21 * dp;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                moved = far = false;
                longFired = dragging = twoFinger = false;
                downT = e.getEventTime();
                restX = restY = wheelAcc = 0;
                lastT = e.getEventTime();
                inStrip = downX > getWidth() - stripW;
                if (!inStrip) postDelayed(longPress, LONG_MS);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                // second finger: a two-finger tap (right click), unless a long click is already held
                if (!dragging && !inStrip && e.getPointerCount() == 2) {
                    twoFinger = true;
                    removeCallbacks(longPress);
                }
                return true;
            case MotionEvent.ACTION_MOVE: {
                float x = e.getX(), y = e.getY();
                double dist = Math.hypot(x - downX, y - downY);
                if (!moved && dist > slop) {
                    moved = true;
                    lastX = x;   // the first move starts from here (no jump)
                    lastY = y;
                }
                if (!far && dist > TAP_DP * dp) {
                    far = true;
                    removeCallbacks(longPress);
                }
                if (inStrip) {
                    wheelAcc += lastY - y;   // finger up = scroll up
                    int steps = (int) (wheelAcc / wheelStep);
                    if (steps != 0) {
                        wheelAcc -= steps * wheelStep;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        act.mouse(0, 0, steps, 0);
                    }
                } else if (twoFinger) {
                    // two fingers down: no pointer movement, only waiting for a right-click tap
                } else if (moved) {
                    float gain = speed(Sender.get(getContext()));
                    restX += (x - lastX) * gain;
                    restY += (y - lastY) * gain;
                    int ix = (int) restX, iy = (int) restY;
                    if (ix != 0 || iy != 0) {
                        restX -= ix;
                        restY -= iy;
                        act.mouse(ix, iy, 0, 0);
                    }
                }
                lastX = x;
                lastY = y;
                lastT = e.getEventTime();
                return true;
            }
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                if (dragging) {
                    dragging = false;
                    act.mouse(0, 0, 0, 4);   // long click / drag ends
                } else if (twoFinger) {
                    if (!far && e.getEventTime() - downT < TAP_MS + LONG_MS) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        act.mouse(0, 0, 0, 2);
                    }
                } else if (!inStrip && !far && !longFired && e.getEventTime() - downT < TAP_MS + LONG_MS) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    act.mouse(0, 0, 0, 1);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                if (dragging) {
                    dragging = false;
                    act.mouse(0, 0, 0, 4);
                }
                return true;
        }
        return super.onTouchEvent(e);
    }
}
