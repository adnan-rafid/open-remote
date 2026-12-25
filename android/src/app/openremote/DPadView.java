package app.openremote;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Round direction pad: four arrow wedges around a central OK key. Arrows repeat while held. */
final class DPadView extends View {
    private static final int NONE = -1, R_UP = 0, R_RIGHT = 1, R_DOWN = 2, R_LEFT = 3, R_OK = 4;
    private static final int[] CMD = {MainActivity.UP, MainActivity.RIGHT, MainActivity.DOWN, MainActivity.LEFT, MainActivity.OK};
    private static final float CENTER = 0.38f;

    private final KeyHost act;
    private final float sizeScale;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private int pressed = NONE;

    /** @param sizeScale fraction of the available square the pad fills (room for corner keys). */
    DPadView(KeyHost act, float sizeScale) {
        super(act.ctx());
        this.act = act;
        this.sizeScale = sizeScale;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        text.setTypeface(MainActivity.MEDIUM);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(Color.WHITE);
        setContentDescription("Direction pad");
    }

    DPadView(KeyHost act) {
        this(act, 1f);
    }

    private float radius() {
        return Math.min(getWidth(), getHeight()) / 2f * sizeScale - 2f;
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = radius();
        float d = getResources().getDisplayMetrics().density;

        fill.setColor(MainActivity.SURFACE);
        c.drawCircle(cx, cy, r, fill);

        if (pressed >= R_UP && pressed <= R_LEFT) {
            oval.set(cx - r, cy - r, cx + r, cy + r);
            fill.setColor(MainActivity.SURFACE_HI);
            c.drawArc(oval, 225 + pressed * 90, 90, true, fill);
        }

        stroke.setStrokeWidth(1.2f * d);
        stroke.setColor(MainActivity.LINE);
        c.drawCircle(cx, cy, r - 0.6f * d, stroke);

        // Chevrons
        float cr = r * 0.70f, k = r * 0.075f;
        stroke.setStrokeWidth(Math.max(2.5f * d, r * 0.022f));
        for (int i = 0; i < 4; i++) {
            stroke.setColor(pressed == i ? MainActivity.TEXT : MainActivity.MUTED);
            double a = Math.toRadians(-90 + i * 90);
            float px = cx + (float) Math.cos(a) * cr, py = cy + (float) Math.sin(a) * cr;
            float ux = (float) Math.cos(a), uy = (float) Math.sin(a);   // pointing outwards
            float vx = -uy, vy = ux;                                      // perpendicular
            float tipX = px + ux * k, tipY = py + uy * k;
            c.drawLine(tipX, tipY, px - ux * k + vx * k * 1.3f, py - uy * k + vy * k * 1.3f, stroke);
            c.drawLine(tipX, tipY, px - ux * k - vx * k * 1.3f, py - uy * k - vy * k * 1.3f, stroke);
        }

        // Centre OK
        float ok = r * CENTER;
        fill.setColor(MainActivity.BG);
        c.drawCircle(cx, cy, ok + 5 * d, fill);
        fill.setColor(pressed == R_OK ? Color.parseColor("#6FA3FF") : MainActivity.ACCENT);
        c.drawCircle(cx, cy, ok, fill);
        text.setTextSize(Math.max(16 * d, ok * 0.42f));
        Paint.FontMetrics fm = text.getFontMetrics();
        c.drawText("OK", cx, cy - (fm.ascent + fm.descent) / 2f, text);
    }

    private int regionAt(float x, float y) {
        float dx = x - getWidth() / 2f, dy = y - getHeight() / 2f, r = radius();
        float dist = (float) Math.hypot(dx, dy);
        if (dist > r) return NONE;
        if (dist <= r * (CENTER + 0.03f)) return R_OK;
        if (Math.abs(dx) > Math.abs(dy)) return dx > 0 ? R_RIGHT : R_LEFT;
        return dy > 0 ? R_DOWN : R_UP;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int reg = regionAt(e.getX(), e.getY());
                if (reg == NONE) return false;
                pressed = reg;
                invalidate();
                act.press(this, CMD[reg], reg != R_OK);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                pressed = NONE;
                invalidate();
                act.release();
                return true;
            default:
                return true;
        }
    }
}
