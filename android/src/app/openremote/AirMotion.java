package app.openremote;

/**
 * The air mouse's maths, free of Android classes so it can be tested on a PC.
 * Input: the phone's turn rate (gyroscope, rad/s, device axes) and which way is up (gravity).
 * Output: pointer counts, or arrow steps for flick mode.
 *
 * Turns are measured around the room's vertical (left/right) and around the level line across
 * the pointing direction (up/down), so a wrist that is rolled a bit still moves the pointer straight.
 */
final class AirMotion {
    static final int NONE = 0, LEFT = 1, RIGHT = 2, UP = 3, DOWN = 4;

    /** Pointer counts per radian at 1.0x; the TV adds its own acceleration on top. */
    static final float COUNTS_PER_RAD = 1400f;
    /** Turn rates under this are hand tremor and sensor noise. */
    private static final float STILL = 0.02f;
    private static final float SMOOTH_UNTIL = 0.6f, SMOOTH_MIN = 0.3f;

    /** Flick mode: a step past FIRE, ready again below REARM, repeats while the phone stays tilted. */
    private static final float FIRE = (float) Math.toRadians(13), REARM = (float) Math.toRadians(7);
    private static final float RECENTRE_PER_S = 0.4f;
    private static final float FIRST_REPEAT_S = 0.55f, NEXT_REPEAT_S = 0.28f;

    private float ux = 0, uy = 0, uz = 1;   // up, in device axes (flat on a table = +z)
    private float right, down;              // smoothed turn rates: + = right, + = down
    private float restX, restY;
    private float tiltX, tiltY, heldFor, nextRepeat;
    private int fired = NONE;

    /** Counts to send after {@link #pointer}. */
    int outX, outY;

    /** New hold: the way the phone points now becomes the centre. */
    void begin() {
        right = down = restX = restY = tiltX = tiltY = heldFor = 0;
        fired = NONE;
        outX = outY = 0;
    }

    void up(float x, float y, float z) {
        float n = (float) Math.sqrt(x * x + y * y + z * z);
        if (n < 1f) return;   // free fall or no data
        ux = x / n;
        uy = y / n;
        uz = z / n;
    }

    private float rateRight(float gx, float gy, float gz) {
        return -(gx * ux + gy * uy + gz * uz);   // clockwise seen from above = right
    }

    private float rateDown(float gx, float gy, float gz) {
        // level axis pointing to the phone's right: (top edge direction) x (up)
        float ax = uz, az = -ux;
        float n = (float) Math.sqrt(ax * ax + az * az);
        if (n < 0.35f) return -gx;   // phone held upright: use its own side-to-side axis
        return -(gx * ax + gz * az) / n;
    }

    /** One gyro sample in pointer mode. True when there is something to send in outX / outY. */
    boolean pointer(float gx, float gy, float gz, float dt, float gain) {
        float r = rateRight(gx, gy, gz), d = rateDown(gx, gy, gz);
        float speed = (float) Math.sqrt(r * r + d * d);
        if (speed < STILL) r = d = 0;
        // Slow = smoothed, for small targets. Fast = straight through, no lag.
        float a = Math.max(SMOOTH_MIN, Math.min(1f, speed / SMOOTH_UNTIL));
        right += (r - right) * a;
        down += (d - down) * a;
        restX += right * dt * COUNTS_PER_RAD * gain;
        restY += down * dt * COUNTS_PER_RAD * gain;
        outX = (int) restX;
        outY = (int) restY;
        restX -= outX;
        restY -= outY;
        return outX != 0 || outY != 0;
    }

    /** One gyro sample in flick mode: the arrow to send now, or NONE. */
    int flick(float gx, float gy, float gz, float dt) {
        tiltX += rateRight(gx, gy, gz) * dt;
        tiltY += rateDown(gx, gy, gz) * dt;
        float far = Math.max(Math.abs(tiltX), Math.abs(tiltY));
        if (far < REARM) {
            fired = NONE;
            float keep = Math.max(0f, 1f - RECENTRE_PER_S * dt);   // the hand settles: follow it slowly
            tiltX *= keep;
            tiltY *= keep;
            return NONE;
        }
        if (fired != NONE) {
            heldFor += dt;
            if (far < FIRE || heldFor < nextRepeat) return NONE;
            nextRepeat += NEXT_REPEAT_S;
            return fired;
        }
        if (far < FIRE) return NONE;
        fired = Math.abs(tiltX) >= Math.abs(tiltY) ? (tiltX > 0 ? RIGHT : LEFT) : (tiltY > 0 ? DOWN : UP);
        heldFor = 0;
        nextRepeat = FIRST_REPEAT_S;
        return fired;
    }
}
