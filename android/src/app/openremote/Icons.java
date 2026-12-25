package app.openremote;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** Small stroke icons drawn in code, so no glyph depends on the phone's fonts. */
final class Icons {
    static final int NONE = 0, POWER = 1, MENU = 2, BACK = 3, EXIT = 4, INFO = 5, SOURCE = 6,
            USB = 7, SOUND = 8, ZOOM = 9, STOP = 10, MUTE = 11, HOME = 12,
            PREV = 13, REW = 14, PLAY_PAUSE = 15, FFWD = 16, NEXT = 17, MIC = 18, KEYBOARD = 19, MOUSE = 20,
            APPS = 21, SCREEN = 22, FLOAT = 23, GAUGE = 24, BLUETOOTH = 25, VOL_DOWN = 26, VOL_UP = 27, AIR = 28;

    private static final Path PATH = new Path();
    private static final RectF R = new RectF();

    private Icons() {}

    /** Triangle centred on (cx, cy), half-height h, pointing right (dir 1) or left (dir -1). */
    private static void tri(Path path, float cx, float cy, float h, float dir) {
        path.reset();
        path.moveTo(cx - dir * h * 0.5f, cy - h);
        path.lineTo(cx + dir * h * 0.6f, cy);
        path.lineTo(cx - dir * h * 0.5f, cy + h);
        path.close();
    }

    /** Draws icon {@code type} centred on (cx, cy) inside a box of side {@code s}. */
    static void draw(Canvas c, int type, float cx, float cy, float s, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, s * 0.085f));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path path = PATH;
        path.reset();

        switch (type) {
            case POWER: {
                float r = s * 0.36f, oy = cy + s * 0.05f;
                R.set(cx - r, oy - r, cx + r, oy + r);
                c.drawArc(R, -55, 290, false, p);
                c.drawLine(cx, cy - s * 0.45f, cx, cy - s * 0.02f, p);
                break;
            }
            case MENU:
                for (int i = -1; i <= 1; i++) {
                    float y = cy + i * s * 0.25f;
                    c.drawLine(cx - s * 0.36f, y, cx + s * 0.36f, y, p);
                }
                break;
            case BACK:
                path.moveTo(cx - s * 0.30f, cy - s * 0.18f);
                path.lineTo(cx + s * 0.10f, cy - s * 0.18f);
                path.cubicTo(cx + s * 0.44f, cy - s * 0.18f, cx + s * 0.44f, cy + s * 0.34f,
                        cx + s * 0.10f, cy + s * 0.34f);
                path.lineTo(cx - s * 0.20f, cy + s * 0.34f);
                c.drawPath(path, p);
                c.drawLine(cx - s * 0.30f, cy - s * 0.18f, cx - s * 0.13f, cy - s * 0.35f, p);
                c.drawLine(cx - s * 0.30f, cy - s * 0.18f, cx - s * 0.13f, cy - s * 0.01f, p);
                break;
            case EXIT:
                path.moveTo(cx + s * 0.06f, cy - s * 0.38f);
                path.lineTo(cx - s * 0.36f, cy - s * 0.38f);
                path.lineTo(cx - s * 0.36f, cy + s * 0.38f);
                path.lineTo(cx + s * 0.06f, cy + s * 0.38f);
                c.drawPath(path, p);
                c.drawLine(cx - s * 0.10f, cy, cx + s * 0.42f, cy, p);
                c.drawLine(cx + s * 0.42f, cy, cx + s * 0.25f, cy - s * 0.17f, p);
                c.drawLine(cx + s * 0.42f, cy, cx + s * 0.25f, cy + s * 0.17f, p);
                break;
            case INFO: {
                c.drawCircle(cx, cy, s * 0.40f, p);
                c.drawLine(cx, cy - s * 0.02f, cx, cy + s * 0.20f, p);
                Paint f = new Paint(p);
                f.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy - s * 0.18f, s * 0.055f, f);
                break;
            }
            case SOURCE:
                R.set(cx - s * 0.42f, cy - s * 0.32f, cx + s * 0.42f, cy + s * 0.20f);
                c.drawRoundRect(R, s * 0.07f, s * 0.07f, p);
                c.drawLine(cx - s * 0.16f, cy + s * 0.40f, cx + s * 0.16f, cy + s * 0.40f, p);
                c.drawLine(cx - s * 0.16f, cy - s * 0.06f, cx + s * 0.14f, cy - s * 0.06f, p);
                c.drawLine(cx + s * 0.14f, cy - s * 0.06f, cx + s * 0.02f, cy - s * 0.17f, p);
                c.drawLine(cx + s * 0.14f, cy - s * 0.06f, cx + s * 0.02f, cy + s * 0.05f, p);
                break;
            case USB: {
                Paint f = new Paint(p);
                f.setStyle(Paint.Style.FILL);
                c.drawLine(cx, cy + s * 0.34f, cx, cy - s * 0.30f, p);
                path.moveTo(cx, cy - s * 0.46f);
                path.lineTo(cx - s * 0.10f, cy - s * 0.30f);
                path.lineTo(cx + s * 0.10f, cy - s * 0.30f);
                path.close();
                c.drawPath(path, f);
                path.reset();
                path.moveTo(cx, cy + s * 0.14f);
                path.lineTo(cx - s * 0.24f, cy - s * 0.02f);
                path.lineTo(cx - s * 0.24f, cy - s * 0.12f);
                c.drawPath(path, p);
                c.drawCircle(cx - s * 0.24f, cy - s * 0.16f, s * 0.06f, f);
                path.reset();
                path.moveTo(cx, cy + s * 0.22f);
                path.lineTo(cx + s * 0.24f, cy + s * 0.06f);
                path.lineTo(cx + s * 0.24f, cy - s * 0.06f);
                c.drawPath(path, p);
                R.set(cx + s * 0.18f, cy - s * 0.16f, cx + s * 0.30f, cy - s * 0.04f);
                c.drawRect(R, f);
                c.drawCircle(cx, cy + s * 0.38f, s * 0.08f, f);
                break;
            }
            case SOUND: {
                float[] xs = {-0.27f, -0.09f, 0.09f, 0.27f};
                float[] hs = {0.30f, 0.62f, 0.44f, 0.72f};
                for (int i = 0; i < 4; i++) {
                    float x = cx + xs[i] * s, h = hs[i] * s / 2f;
                    c.drawLine(x, cy - h, x, cy + h, p);
                }
                break;
            }
            case ZOOM: {
                float l = cx - s * 0.42f, r = cx + s * 0.42f, t = cy - s * 0.30f, b = cy + s * 0.30f, k = s * 0.17f;
                c.drawLine(l, t, l + k, t, p); c.drawLine(l, t, l, t + k, p);
                c.drawLine(r, t, r - k, t, p); c.drawLine(r, t, r, t + k, p);
                c.drawLine(l, b, l + k, b, p); c.drawLine(l, b, l, b - k, p);
                c.drawLine(r, b, r - k, b, p); c.drawLine(r, b, r, b - k, p);
                break;
            }
            case STOP: {
                Paint f = new Paint(p);
                f.setStyle(Paint.Style.FILL);
                float h = s * 0.24f;
                R.set(cx - h, cy - h, cx + h, cy + h);
                c.drawRoundRect(R, s * 0.06f, s * 0.06f, f);
                break;
            }
            case MUTE:
                path.moveTo(cx - s * 0.42f, cy - s * 0.12f);
                path.lineTo(cx - s * 0.25f, cy - s * 0.12f);
                path.lineTo(cx - s * 0.03f, cy - s * 0.33f);
                path.lineTo(cx - s * 0.03f, cy + s * 0.33f);
                path.lineTo(cx - s * 0.25f, cy + s * 0.12f);
                path.lineTo(cx - s * 0.42f, cy + s * 0.12f);
                path.close();
                c.drawPath(path, p);
                c.drawLine(cx + s * 0.15f, cy - s * 0.13f, cx + s * 0.41f, cy + s * 0.13f, p);
                c.drawLine(cx + s * 0.15f, cy + s * 0.13f, cx + s * 0.41f, cy - s * 0.13f, p);
                break;
            case PREV:
            case NEXT: {
                Paint f = new Paint(p);
                f.setStyle(Paint.Style.FILL);
                float dir = type == NEXT ? 1f : -1f;
                tri(path, cx - dir * s * 0.10f, cy, s * 0.30f, dir);
                c.drawPath(path, f);
                c.drawLine(cx + dir * s * 0.26f, cy - s * 0.26f, cx + dir * s * 0.26f, cy + s * 0.26f, p);
                break;
            }
            case REW:
            case FFWD: {
                Paint f = new Paint(p);
                f.setStyle(Paint.Style.FILL);
                float dir = type == FFWD ? 1f : -1f;
                tri(path, cx - dir * s * 0.17f, cy, s * 0.30f, dir);
                c.drawPath(path, f);
                tri(path, cx + dir * s * 0.17f, cy, s * 0.30f, dir);
                c.drawPath(path, f);
                break;
            }
            case PLAY_PAUSE: {
                Paint f = new Paint(p);
                f.setStyle(Paint.Style.FILL);
                tri(path, cx - s * 0.14f, cy, s * 0.30f, 1f);
                c.drawPath(path, f);
                c.drawLine(cx + s * 0.20f, cy - s * 0.24f, cx + s * 0.20f, cy + s * 0.24f, p);
                c.drawLine(cx + s * 0.38f, cy - s * 0.24f, cx + s * 0.38f, cy + s * 0.24f, p);
                break;
            }
            case MIC: {
                R.set(cx - s * 0.13f, cy - s * 0.40f, cx + s * 0.13f, cy + s * 0.08f);
                c.drawRoundRect(R, s * 0.13f, s * 0.13f, p);
                R.set(cx - s * 0.27f, cy - s * 0.16f, cx + s * 0.27f, cy + s * 0.22f);
                c.drawArc(R, 0, 180, false, p);
                c.drawLine(cx, cy + s * 0.22f, cx, cy + s * 0.38f, p);
                c.drawLine(cx - s * 0.14f, cy + s * 0.38f, cx + s * 0.14f, cy + s * 0.38f, p);
                break;
            }
            case KEYBOARD: {
                R.set(cx - s * 0.44f, cy - s * 0.26f, cx + s * 0.44f, cy + s * 0.26f);
                c.drawRoundRect(R, s * 0.07f, s * 0.07f, p);
                Paint dot = new Paint(p);
                dot.setStyle(Paint.Style.FILL);
                float r = s * 0.045f;
                for (int row = 0; row < 2; row++) {
                    for (int col = 0; col < 5; col++) {
                        c.drawCircle(cx - s * 0.28f + col * s * 0.14f, cy - s * 0.11f + row * s * 0.12f, r, dot);
                    }
                }
                c.drawLine(cx - s * 0.18f, cy + s * 0.14f, cx + s * 0.18f, cy + s * 0.14f, p);
                break;
            }
            case MOUSE: {
                R.set(cx - s * 0.24f, cy - s * 0.38f, cx + s * 0.24f, cy + s * 0.38f);
                c.drawRoundRect(R, s * 0.24f, s * 0.24f, p);
                c.drawLine(cx, cy - s * 0.38f, cx, cy - s * 0.10f, p);
                c.drawLine(cx - s * 0.24f, cy - s * 0.10f, cx + s * 0.24f, cy - s * 0.10f, p);
                break;
            }
            case APPS: {
                float q = s * 0.17f, g = s * 0.06f;
                for (int i = 0; i < 2; i++) {
                    for (int j = 0; j < 2; j++) {
                        float x = cx - g - 2 * q + j * (2 * q + 2 * g), y = cy - g - 2 * q + i * (2 * q + 2 * g);
                        R.set(x, y, x + 2 * q, y + 2 * q);
                        c.drawRoundRect(R, s * 0.06f, s * 0.06f, p);
                    }
                }
                break;
            }
            case SCREEN: {
                R.set(cx - s * 0.42f, cy - s * 0.30f, cx + s * 0.42f, cy + s * 0.20f);
                c.drawRoundRect(R, s * 0.06f, s * 0.06f, p);
                c.drawLine(cx - s * 0.18f, cy + s * 0.36f, cx + s * 0.18f, cy + s * 0.36f, p);
                c.drawLine(cx, cy + s * 0.20f, cx, cy + s * 0.36f, p);
                break;
            }
            case FLOAT: {
                R.set(cx - s * 0.40f, cy - s * 0.34f, cx + s * 0.40f, cy + s * 0.34f);
                c.drawRoundRect(R, s * 0.08f, s * 0.08f, p);
                Paint f = new Paint(p);
                f.setStyle(Paint.Style.FILL);
                R.set(cx + s * 0.02f, cy + s * 0.0f, cx + s * 0.30f, cy + s * 0.24f);
                c.drawRoundRect(R, s * 0.05f, s * 0.05f, f);
                break;
            }
            case VOL_DOWN:
            case VOL_UP: {
                path.moveTo(cx - s * 0.42f, cy - s * 0.12f);
                path.lineTo(cx - s * 0.25f, cy - s * 0.12f);
                path.lineTo(cx - s * 0.03f, cy - s * 0.33f);
                path.lineTo(cx - s * 0.03f, cy + s * 0.33f);
                path.lineTo(cx - s * 0.25f, cy + s * 0.12f);
                path.lineTo(cx - s * 0.42f, cy + s * 0.12f);
                path.close();
                c.drawPath(path, p);
                c.drawLine(cx + s * 0.14f, cy, cx + s * 0.42f, cy, p);
                if (type == VOL_UP) c.drawLine(cx + s * 0.28f, cy - s * 0.14f, cx + s * 0.28f, cy + s * 0.14f, p);
                break;
            }
            case AIR: {   // phone with a tilt arc on each side
                R.set(cx - s * 0.17f, cy - s * 0.36f, cx + s * 0.17f, cy + s * 0.36f);
                c.drawRoundRect(R, s * 0.08f, s * 0.08f, p);
                c.drawLine(cx - s * 0.04f, cy + s * 0.24f, cx + s * 0.04f, cy + s * 0.24f, p);
                R.set(cx - s * 0.40f, cy - s * 0.40f, cx + s * 0.40f, cy + s * 0.40f);
                c.drawArc(R, -24, 48, false, p);
                c.drawArc(R, 156, 48, false, p);
                break;
            }
            case GAUGE: {
                R.set(cx - s * 0.38f, cy - s * 0.30f, cx + s * 0.38f, cy + s * 0.46f);
                c.drawArc(R, 160, 220, false, p);
                c.drawLine(cx, cy + s * 0.08f, cx + s * 0.20f, cy - s * 0.12f, p);
                break;
            }
            case BLUETOOTH: {
                path.moveTo(cx - s * 0.22f, cy - s * 0.18f);
                path.lineTo(cx + s * 0.22f, cy + s * 0.20f);
                path.lineTo(cx, cy + s * 0.40f);
                path.lineTo(cx, cy - s * 0.40f);
                path.lineTo(cx + s * 0.22f, cy - s * 0.20f);
                path.lineTo(cx - s * 0.22f, cy + s * 0.18f);
                c.drawPath(path, p);
                break;
            }
            case HOME:
                path.moveTo(cx - s * 0.42f, cy - s * 0.02f);
                path.lineTo(cx, cy - s * 0.38f);
                path.lineTo(cx + s * 0.42f, cy - s * 0.02f);
                c.drawPath(path, p);
                path.reset();
                path.moveTo(cx - s * 0.29f, cy - s * 0.12f);
                path.lineTo(cx - s * 0.29f, cy + s * 0.36f);
                path.lineTo(cx + s * 0.29f, cy + s * 0.36f);
                path.lineTo(cx + s * 0.29f, cy - s * 0.12f);
                c.drawPath(path, p);
                path.reset();
                path.moveTo(cx - s * 0.08f, cy + s * 0.36f);
                path.lineTo(cx - s * 0.08f, cy + s * 0.12f);
                path.lineTo(cx + s * 0.08f, cy + s * 0.12f);
                path.lineTo(cx + s * 0.08f, cy + s * 0.36f);
                c.drawPath(path, p);
                break;
            default:
                break;
        }
    }
}
