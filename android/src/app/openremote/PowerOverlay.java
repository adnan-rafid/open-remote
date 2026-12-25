package app.openremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * Shown while Power is held. The thumb covers the button and its ring, so the countdown is drawn
 * big in the middle of the screen, with a thin bar along the top edge. Touches pass through.
 */
final class PowerOverlay extends View {
    private final float dp;
    private final Paint dim = new Paint(), ring = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG), sub = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float progress;
    private String heading = "", line1 = "Keep holding Power", line2 = "Let go to cancel";

    PowerOverlay(Context c) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
        dim.setColor(0xF5050609);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.ROUND);
        ring.setStrokeWidth(9 * dp);
        fill.setColor(MainActivity.POWER_RED);
        title.setColor(0xFFFFFFFF);
        title.setTextAlign(Paint.Align.CENTER);
        title.setTextSize(20 * getResources().getDisplayMetrics().scaledDensity);
        title.setTypeface(MainActivity.MEDIUM);
        sub.setColor(0xFFC9CED8);
        sub.setTextAlign(Paint.Align.CENTER);
        sub.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
        sub.setTypeface(Typeface.DEFAULT);
        setVisibility(GONE);
    }

    void show(String heading, float p) {
        this.heading = heading;
        progress = p;
        if (getVisibility() != VISIBLE) {
            setAlpha(0f);
            setVisibility(VISIBLE);
            animate().alpha(1f).setDuration(120).start();
        }
        invalidate();
    }

    void hide() {
        animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
            @Override public void run() { setVisibility(GONE); progress = 0f; }
        }).start();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f - 40 * dp;
        c.drawRect(0, 0, w, h, dim);
        // thin bar along the top edge
        Paint bar = new Paint();
        bar.setColor(0x40E5484D);
        c.drawRect(0, 0, w, 4 * dp, bar);
        bar.setColor(MainActivity.POWER_RED);
        c.drawRect(0, 0, w * progress, 4 * dp, bar);
        // ring
        float rad = 80 * dp;
        r.set(cx - rad, cy - rad, cx + rad, cy + rad);
        ring.setColor(0x26FFFFFF);
        c.drawArc(r, 0, 360, false, ring);
        ring.setColor(MainActivity.POWER_RED);
        c.drawArc(r, -90, 360 * progress, false, ring);
        c.drawCircle(cx, cy, 48 * dp, fill);
        Icons.draw(c, Icons.POWER, cx, cy, 44 * dp, 0xFFFFFFFF);
        float ty = cy + rad + 44 * dp;
        c.drawText(heading, cx, ty, title);
        c.drawText(line1, cx, ty + 30 * dp, sub);
        c.drawText(line2, cx, ty + 52 * dp, sub);
    }
}
