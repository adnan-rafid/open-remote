package app.openremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Air mouse: while the thumb rests here, tilting the phone moves the TV's pointer, or (flick
 * mode) the highlighted item one arrow step at a time. Lifting the thumb stops it, which is also
 * how the aim is re-centred. A quick tap clicks / sends OK, and nothing moves during a tap.
 */
final class AirPadView extends View implements SensorEventListener {
    static final String PREF_SPEED = "air_gain";
    /** Movement starts this long after the thumb lands, so a tap never shakes the pointer. */
    private static final long START_MS = 140, TAP_MS = 260;

    private final KeyHost act;
    private final String speedKey;
    private final SensorManager sensors;
    private final Sensor gyro, gravity;
    private final AirMotion motion = new AirMotion();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float dp, sp;

    private boolean flick, down, moving, listening;
    private long downT, lastNs;
    private float gain = 1f;

    private final Runnable start = new Runnable() {
        @Override public void run() {
            if (!down) return;
            motion.begin();
            lastNs = 0;
            moving = true;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            invalidate();
        }
    };

    static boolean available(Context c) {
        SensorManager m = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        return m != null && m.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null;
    }

    static String speedKey(Device d) { return PREF_SPEED + "_" + d.id; }

    AirPadView(KeyHost act, Device d, boolean flick) {
        super(act.ctx());
        this.act = act;
        speedKey = speedKey(d);
        sensors = (SensorManager) act.ctx().getSystemService(Context.SENSOR_SERVICE);
        gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        Sensor g = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        gravity = g != null ? g : sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        dp = getResources().getDisplayMetrics().density;
        sp = getResources().getDisplayMetrics().scaledDensity;
        text.setTextAlign(Paint.Align.CENTER);
        setFlick(flick);
    }

    void setFlick(boolean on) {
        stop();
        flick = on;
        setContentDescription(on
                ? "Air flick: hold and flick the phone to move the selection, tap for OK"
                : "Air mouse: hold and tilt the phone to move the pointer, tap to click");
        invalidate();
    }

    /** The sensors run only while this view is really on screen. */
    @Override
    public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible && !listening && gyro != null) {
            listening = true;
            sensors.registerListener(this, gyro, 10000);
            if (gravity != null) sensors.registerListener(this, gravity, SensorManager.SENSOR_DELAY_UI);
        } else if (!visible && listening) {
            listening = false;
            sensors.unregisterListener(this);
            stop();
        }
    }

    private void stop() {
        removeCallbacks(start);
        down = moving = false;
        invalidate();
    }

    @Override public void onAccuracyChanged(Sensor s, int accuracy) {}

    @Override
    public void onSensorChanged(SensorEvent e) {
        float[] v = e.values;
        if (e.sensor.getType() != Sensor.TYPE_GYROSCOPE) {
            motion.up(v[0], v[1], v[2]);
            return;
        }
        if (!moving) return;
        float dt = lastNs == 0 ? 0f : (e.timestamp - lastNs) / 1e9f;
        lastNs = e.timestamp;
        if (dt <= 0f) return;
        dt = Math.min(dt, 0.05f);
        if (!flick) {
            if (motion.pointer(v[0], v[1], v[2], dt, gain)) act.mouse(motion.outX, motion.outY, 0, 0);
            return;
        }
        int key;
        switch (motion.flick(v[0], v[1], v[2], dt)) {
            case AirMotion.LEFT: key = MainActivity.LEFT; break;
            case AirMotion.RIGHT: key = MainActivity.RIGHT; break;
            case AirMotion.UP: key = MainActivity.UP; break;
            case AirMotion.DOWN: key = MainActivity.DOWN; break;
            default: return;
        }
        act.tap(this, key, HapticFeedbackConstants.KEYBOARD_TAP);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = true;
                downT = e.getEventTime();
                gain = Sender.get(getContext()).prefs().getFloat(speedKey, 1f);
                postDelayed(start, START_MS);
                return true;
            case MotionEvent.ACTION_UP: {
                boolean tap = down && !moving && e.getEventTime() - downT < TAP_MS;
                stop();
                if (!tap) return true;
                if (flick) {
                    act.tap(this, MainActivity.OK, HapticFeedbackConstants.KEYBOARD_TAP);
                } else {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    act.mouse(0, 0, 0, 1);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                stop();
                return true;
            default:
                return true;
        }
    }

    /** Text sits in the upper part, clear of the thumb. */
    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), sw = 1.5f * dp;
        r.set(sw / 2, sw / 2, w - sw / 2, h - sw / 2);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(moving ? 0xFF16264A : 0xFF1F232C);
        c.drawRoundRect(r, 16 * dp, 16 * dp, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(sw);
        paint.setColor(moving ? MainActivity.ACCENT : MainActivity.LINE);
        c.drawRoundRect(r, 16 * dp, 16 * dp, paint);

        String title;
        String[] lines;
        if (moving) {
            title = flick ? "Flick to move" : "Pointer is moving";
            lines = new String[]{"Lift your thumb to stop"};
        } else if (flick) {
            title = "Hold and flick the phone";
            lines = new String[]{"One flick moves one step", "Stay tilted to keep going", "Quick tap: OK"};
        } else {
            title = "Hold and tilt the phone";
            lines = new String[]{"Lift your thumb to stop", "Quick tap: click"};
        }
        float icon = 48 * dp, titleSize = 17 * sp, lineSize = 14 * sp, step = 21 * sp;
        float need = titleSize + 8 * dp + step * lines.length;
        boolean showIcon = h > need + icon + 44 * dp;
        float y = showIcon ? Math.max(16 * dp, h * 0.09f) : Math.max(8 * dp, (h - need) / 2f);
        if (showIcon) {
            Icons.draw(c, Icons.AIR, w / 2f, y + icon / 2f, icon, moving ? 0xFFA9C6FF : MainActivity.MUTED);
            y += icon + 12 * dp;
        }
        text.setTypeface(MainActivity.MEDIUM);
        text.setColor(MainActivity.TEXT);
        fit(titleSize, title, w - 20 * dp);
        c.drawText(title, w / 2f, y + titleSize * 0.85f, text);
        y += titleSize + 8 * dp;
        text.setTypeface(android.graphics.Typeface.DEFAULT);
        text.setColor(moving ? 0xFFC4D6FF : 0xFF9BA3B1);
        for (String l : lines) {
            fit(lineSize, l, w - 20 * dp);
            c.drawText(l, w / 2f, y + lineSize, text);
            y += step;
        }
    }

    private void fit(float size, String s, float max) {
        text.setTextSize(size);
        float tw = text.measureText(s);
        if (tw > max) text.setTextSize(size * max / tw);
    }

    /** Wheel strip beside the air mouse: one wheel step per 24 phone pixels, like the touchpad's. */
    static final class Strip extends View {
        private static final float WHEEL_PX = 24f;
        private final KeyHost act;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float lastY, acc;

        Strip(KeyHost act) {
            super(act.ctx());
            this.act = act;
            setContentDescription("Scroll strip: drag up or down to scroll");
        }

        @Override
        protected void onDraw(Canvas c) {
            float dp = getResources().getDisplayMetrics().density, w = getWidth(), h = getHeight(), sx = w / 2f;
            r.set(0, 0, w, h);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF22262F);
            c.drawRoundRect(r, 14 * dp, 14 * dp, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(2 * dp);
            p.setColor(MainActivity.MUTED);
            float cs = 6 * dp, top = 22 * dp, bot = h - 22 * dp;
            c.drawLine(sx - cs, top + cs / 2, sx, top - cs / 2, p);
            c.drawLine(sx, top - cs / 2, sx + cs, top + cs / 2, p);
            c.drawLine(sx - cs, bot - cs / 2, sx, bot + cs / 2, p);
            c.drawLine(sx, bot + cs / 2, sx + cs, bot - cs / 2, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF6A7180);
            p.setTextSize(11 * dp);
            p.setTextAlign(Paint.Align.CENTER);
            c.save();
            c.rotate(90, sx, h / 2f);
            c.drawText("scroll", sx, h / 2f + 4 * dp, p);
            c.restore();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                lastY = e.getY();
                acc = 0;
            } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                acc += lastY - e.getY();
                lastY = e.getY();
                int steps = (int) (acc / WHEEL_PX);
                if (steps != 0) {
                    acc -= steps * WHEEL_PX;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    act.mouse(0, 0, steps, 0);
                }
            }
            return true;
        }
    }
}
