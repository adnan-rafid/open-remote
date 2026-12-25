package app.openremote;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Tall pill with + on the top half and − on the bottom half (volume / channel). Repeats while held. */
final class RockerView extends View {
    private static final int NONE = 0, TOP = 1, BOTTOM = 2;

    private final KeyHost act;
    private final String name;
    private final int upCmd, downCmd;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();
    private int pressed = NONE;

    RockerView(KeyHost act, String name, int upCmd, int downCmd) {
        super(act.ctx());
        this.act = act;
        this.name = name;
        this.upCmd = upCmd;
        this.downCmd = downCmd;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        text.setTypeface(MainActivity.MEDIUM);
        text.setTextAlign(Paint.Align.CENTER);
        text.setLetterSpacing(0.12f);
        setContentDescription(name + " up and down");
    }

    private void pillRect() {
        float d = getResources().getDisplayMetrics().density;
        float w = Math.min(getWidth(), 92 * d);
        float l = (getWidth() - w) / 2f;
        rect.set(l, 0, l + w, getHeight());
    }

    @Override
    protected void onDraw(Canvas c) {
        float d = getResources().getDisplayMetrics().density;
        pillRect();
        float rad = rect.width() / 2f;
        fill.setColor(MainActivity.SURFACE_HI);
        c.drawRoundRect(rect, rad, rad, fill);

        if (pressed != NONE) {
            c.save();
            clip.reset();
            clip.addRoundRect(rect, rad, rad, Path.Direction.CW);
            c.clipPath(clip);
            fill.setColor(0x24FFFFFF);
            float mid = rect.centerY();
            if (pressed == TOP) c.drawRect(rect.left, rect.top, rect.right, mid, fill);
            else c.drawRect(rect.left, mid, rect.right, rect.bottom, fill);
            c.restore();
        }

        float cx = rect.centerX(), h = rect.height(), k = Math.min(rect.width() * 0.15f, 13 * d);
        stroke.setStrokeWidth(2.6f * d);
        stroke.setColor(pressed == TOP ? MainActivity.TEXT : 0xFFD5D9E0);
        float ty = rect.top + h * 0.2f;
        c.drawLine(cx - k, ty, cx + k, ty, stroke);
        c.drawLine(cx, ty - k, cx, ty + k, stroke);
        stroke.setColor(pressed == BOTTOM ? MainActivity.TEXT : 0xFFD5D9E0);
        float by = rect.bottom - h * 0.2f;
        c.drawLine(cx - k, by, cx + k, by, stroke);

        text.setColor(MainActivity.MUTED);
        text.setTextSize(12.5f * getResources().getDisplayMetrics().scaledDensity);
        Paint.FontMetrics fm = text.getFontMetrics();
        c.drawText(name, cx, rect.centerY() - (fm.ascent + fm.descent) / 2f, text);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                pillRect();
                if (e.getX() < rect.left || e.getX() > rect.right) return false;
                pressed = e.getY() < rect.centerY() ? TOP : BOTTOM;
                invalidate();
                act.press(this, pressed == TOP ? upCmd : downCmd, true);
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
