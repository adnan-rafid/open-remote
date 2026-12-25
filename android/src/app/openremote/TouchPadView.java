package app.openremote;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** Swipe pad: every 40 dp of drag sends one arrow in the drag direction; a tap sends OK. */
final class TouchPadView extends View {
    private static final float STEP_DP = 40f, SLOP_DP = 10f;
    private static final long TAP_MS = 350;

    private final KeyHost act;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float x0, y0, lastX, lastY, accX, accY, touchX = -1, touchY = -1;
    private long t0;
    private boolean moved;

    TouchPadView(KeyHost act) {
        super(act.ctx());
        this.act = act;
        stroke.setStyle(Paint.Style.STROKE);
        text.setTypeface(MainActivity.MEDIUM);
        text.setTextAlign(Paint.Align.CENTER);
        setContentDescription("Swipe pad: swipe to move, tap for OK");
    }

    @Override
    protected void onDraw(Canvas c) {
        float d = getResources().getDisplayMetrics().density;
        rect.set(0, 0, getWidth(), getHeight());
        fill.setColor(MainActivity.SURFACE);
        c.drawRoundRect(rect, 28 * d, 28 * d, fill);
        stroke.setColor(MainActivity.LINE);
        stroke.setStrokeWidth(1.2f * d);
        rect.inset(0.6f * d, 0.6f * d);
        c.drawRoundRect(rect, 28 * d, 28 * d, stroke);

        // faint dot grid
        fill.setColor(0x14FFFFFF);
        float g = 28 * d;
        for (float y = g; y < getHeight() - g / 2; y += g) {
            for (float x = g; x < getWidth() - g / 2; x += g) {
                c.drawCircle(x, y, 1.6f * d, fill);
            }
        }

        if (touchX >= 0) {
            fill.setColor(0x334C8DFF);
            c.drawCircle(touchX, touchY, 34 * d, fill);
            fill.setColor(0x804C8DFF);
            c.drawCircle(touchX, touchY, 12 * d, fill);
        } else {
            text.setColor(MainActivity.MUTED);
            text.setTextSize(14f * getResources().getDisplayMetrics().scaledDensity);
            float cy = getHeight() / 2f;
            c.drawText("Swipe to move", getWidth() / 2f, cy - 4 * d, text);
            text.setTextSize(12.5f * getResources().getDisplayMetrics().scaledDensity);
            text.setAlpha(170);
            c.drawText("Tap for OK", getWidth() / 2f, cy + 18 * d, text);
            text.setAlpha(255);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float d = getResources().getDisplayMetrics().density;
        float step = STEP_DP * d;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                x0 = lastX = e.getX();
                y0 = lastY = e.getY();
                accX = accY = 0;
                moved = false;
                t0 = e.getEventTime();
                break;
            case MotionEvent.ACTION_MOVE: {
                float x = e.getX(), y = e.getY();
                accX += x - lastX;
                accY += y - lastY;
                lastX = x;
                lastY = y;
                if (Math.hypot(x - x0, y - y0) > SLOP_DP * d) moved = true;
                while (Math.abs(accX) >= step && Math.abs(accX) >= Math.abs(accY)) {
                    boolean right = accX > 0;
                    act.tap(this, right ? MainActivity.RIGHT : MainActivity.LEFT, HapticFeedbackConstants.CLOCK_TICK);
                    accX -= right ? step : -step;
                    accY = 0;
                }
                while (Math.abs(accY) >= step && Math.abs(accY) > Math.abs(accX)) {
                    boolean down = accY > 0;
                    act.tap(this, down ? MainActivity.DOWN : MainActivity.UP, HapticFeedbackConstants.CLOCK_TICK);
                    accY -= down ? step : -step;
                    accX = 0;
                }
                break;
            }
            case MotionEvent.ACTION_UP:
                if (!moved && e.getEventTime() - t0 < TAP_MS) {
                    act.tap(this, MainActivity.OK, HapticFeedbackConstants.KEYBOARD_TAP);
                }
                touchX = touchY = -1;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                touchX = touchY = -1;
                invalidate();
                return true;
            default:
                break;
        }
        touchX = e.getX();
        touchY = e.getY();
        invalidate();
        return true;
    }
}
