package app.openremote;

import android.app.Activity;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The device's screen on the phone: raw `screencap` in a loop over the Wi-Fi link. Tap on the picture = tap there on the device, drag =
 * swipe. Playing video usually shows black: TVs keep the video layer out of screenshots.
 */
public class ScreenActivity extends Activity {
    private Sender sender;
    private Device dev;
    private float dp;
    private ImageView image;
    private LinearLayout root;
    private View[] chrome;        // everything but the picture, hidden in landscape
    private boolean landscape;
    private TextView info;
    private boolean running;
    private Bitmap lastFrame;
    private int devW, devH;          // device screen size, from the last frame

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        sender = Sender.get(this);
        dev = sender.device();
        getWindow().setStatusBarColor(MainActivity.BG);
        getWindow().setNavigationBarColor(MainActivity.BG);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(MainActivity.BG);
        final int side = px(12);
        root.setPadding(side, px(10), side, px(12));   // Android 13-: the insets listener never runs
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @SuppressWarnings("deprecation")
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                if (landscape) v.setPadding(0, 0, 0, 0);
                else v.setPadding(side, px(10) + in.getSystemWindowInsetTop(), side, px(12) + in.getSystemWindowInsetBottom());
                return in.consumeSystemWindowInsets();
            }
        });

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(dev.title + " screen");
        title.setTextColor(MainActivity.TEXT);
        title.setTextSize(22);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(pill("Close", new Runnable() {
            @Override public void run() { finish(); }
        }), new LinearLayout.LayoutParams(-2, px(36)));
        root.addView(head, new LinearLayout.LayoutParams(-1, -2));

        info = new TextView(this);
        info.setTextColor(MainActivity.MUTED);
        info.setTextSize(12.5f);
        info.setText("Connecting…");
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.topMargin = px(4);
        il.bottomMargin = px(8);
        root.addView(info, il);

        image = new ImageView(this);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(MainActivity.SURFACE);
        frame.setCornerRadius(px(8));
        image.setBackground(frame);
        image.setOnTouchListener(new TouchToDevice());
        root.addView(image, new LinearLayout.LayoutParams(-1, px(220)));

        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, px(48));
        gap.topMargin = px(14);
        View r1 = row(key("Back", MainActivity.BACK), key("Home", MainActivity.HOME),
                shell("Recents", "input keyevent 187"));
        root.addView(r1, gap);
        LinearLayout.LayoutParams gap2 = new LinearLayout.LayoutParams(-1, px(48));
        gap2.topMargin = px(10);
        View r2 = row(key("Vol −", MainActivity.VOL_DOWN), key("Mute", MainActivity.MUTE),
                key("Vol +", MainActivity.VOL_UP));
        root.addView(r2, gap2);
        LinearLayout.LayoutParams gap3 = new LinearLayout.LayoutParams(-1, px(48));
        gap3.topMargin = px(10);
        View r3 = row(pill("Landscape", new Runnable() {
            @Override public void run() { setLandscape(true); }
        }), pill("Save screenshot", new Runnable() {
            @Override public void run() { save(); }
        }));
        root.addView(r3, gap3);
        View filler = new View(this);
        root.addView(filler, new LinearLayout.LayoutParams(-1, 0, 1f));
        chrome = new View[]{head, info, r1, r2, r3, filler};
        setContentView(root);
    }

    /**
     * Landscape: the picture alone, full screen, system bars hidden (swipe to peek). Tap and
     * drag still click and swipe on the device. Back returns to the portrait view.
     */
    private void setLandscape(boolean on) {
        landscape = on;
        setRequestedOrientation(on ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        for (View v : chrome) v.setVisibility(on ? View.GONE : View.VISIBLE);
        root.setBackgroundColor(on ? 0xFF000000 : MainActivity.BG);
        if (on) root.setPadding(0, 0, 0, 0); else root.setPadding(px(12), px(10), px(12), px(12));
        root.requestApplyInsets();
        image.setBackground(null);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) image.getLayoutParams();
        lp.height = on ? 0 : px(220);
        lp.weight = on ? 1f : 0f;
        image.setLayoutParams(lp);
        android.view.WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            if (on) {
                c.hide(android.view.WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                c.show(android.view.WindowInsets.Type.systemBars());
            }
        }
        if (!on) {
            GradientDrawable frame = new GradientDrawable();
            frame.setColor(MainActivity.SURFACE);
            frame.setCornerRadius(px(8));
            image.setBackground(frame);
        }
        root.requestApplyInsets();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (landscape) setLandscape(false);
        else super.onBackPressed();
    }

    @Override
    protected void onStart() {
        super.onStart();
        sender.acquire();
        running = true;
        grab();
    }

    @Override
    protected void onStop() {
        super.onStop();
        running = false;
        sender.releaseClient();
    }

    /**
     * Raw `screencap` (no -p): one TV took 4.5 s to encode a 1080p PNG but 0.3 s for
     * raw RGBA. Raw = width, height, format (+ dataspace on Android 8+) then w*h*4 bytes;
     * the header length is whatever is left over. Decoded on the adb thread.
     */
    /** gzip -1 on the device: about 1 s and 1-2 MB (vs 8 MB raw). */
    private static byte[] gunzip(byte[] gz) throws IOException {
        java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(gz), 65536);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(9 * 1024 * 1024);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static Bitmap decodeRaw(byte[] raw) throws IOException {
        if (raw.length < 16) throw new IOException("empty screenshot");
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int w = b.getInt(0), h = b.getInt(4);
        long pixels = (long) w * h * 4;
        if (w <= 0 || h <= 0 || pixels > raw.length) throw new IOException("bad screenshot header");
        int header = (int) (raw.length - pixels);
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bm.copyPixelsFromBuffer(ByteBuffer.wrap(raw, header, (int) pixels));   // RGBA bytes, same layout
        return bm;
    }

    private void grab() {
        if (!running) return;
        final long t0 = SystemClock.uptimeMillis();
        sender.call(new Sender.IoCall<Bitmap>() {
            @Override public Bitmap call(Wire link) throws IOException {
                return decodeRaw(gunzip(((AdbWire) link).link.pull("screencap | gzip -1")));
            }
        }, new Sender.Result<Bitmap>() {
            @Override public void done(Bitmap bm, IOException error) {
                if (!running) return;
                if (error != null || bm == null) {
                    info.setText("No picture: " + (error != null ? error.getMessage() : "empty screenshot") + "  ·  retrying");
                    image.postDelayed(new Runnable() { @Override public void run() { grab(); } }, 1500);
                    return;
                }
                devW = bm.getWidth();
                devH = bm.getHeight();
                image.setImageBitmap(bm);
                lastFrame = bm;
                long ms = SystemClock.uptimeMillis() - t0;
                info.setText(devW + "×" + devH + "  ·  " + ms + " ms a frame  ·  tap = click, drag = swipe");
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) image.getLayoutParams();
                int want = Math.round(image.getWidth() * (float) devH / devW);
                if (!landscape && want > 0 && lp.height != want) {
                    lp.height = want;
                    image.setLayoutParams(lp);
                }
                image.post(new Runnable() { @Override public void run() { grab(); } });
            }
        });
    }

    /** Maps touches on the picture to device pixels: tap = input tap, drag = input swipe. */
    private final class TouchToDevice implements View.OnTouchListener {
        private float x0, y0;
        private long t0;

        @Override public boolean onTouch(View v, MotionEvent e) {
            if (devW == 0) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x0 = e.getX();
                    y0 = e.getY();
                    t0 = e.getEventTime();
                    return true;
                case MotionEvent.ACTION_UP: {
                    int[] a = map(v, x0, y0), bpt = map(v, e.getX(), e.getY());
                    if (a == null || bpt == null) return true;
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (Math.hypot(e.getX() - x0, e.getY() - y0) < 12 * dp) {
                        sender.run("input tap " + a[0] + " " + a[1]);
                    } else {
                        long dur = Math.max(100, Math.min(1500, e.getEventTime() - t0));
                        sender.run("input swipe " + a[0] + " " + a[1] + " " + bpt[0] + " " + bpt[1] + " " + dur);
                    }
                    return true;
                }
            }
            return true;
        }

        /** View point to device pixels, or null outside the picture (FIT_CENTER letterbox). */
        private int[] map(View v, float x, float y) {
            float scale = Math.min(v.getWidth() / (float) devW, v.getHeight() / (float) devH);
            float ox = (v.getWidth() - devW * scale) / 2f, oy = (v.getHeight() - devH * scale) / 2f;
            float dx = (x - ox) / scale, dy = (y - oy) / scale;
            if (dx < 0 || dy < 0 || dx >= devW || dy >= devH) return null;
            return new int[]{Math.round(dx), Math.round(dy)};
        }
    }

    private void save() {
        if (lastFrame == null) {
            Toast.makeText(this, "No picture yet", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = dev.id + "-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".png";
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Remote");
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) {
            Toast.makeText(this, "Couldn't save", Toast.LENGTH_SHORT).show();
            return;
        }
        try (OutputStream o = getContentResolver().openOutputStream(uri)) {
            lastFrame.compress(Bitmap.CompressFormat.PNG, 100, o);
            Toast.makeText(this, "Saved to Pictures/Remote/" + name, Toast.LENGTH_SHORT).show();
        } catch (IOException e) {
            Toast.makeText(this, "Couldn't save: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ small widgets

    private View key(String label, final int cmd) {
        return pill(label, new Runnable() {
            @Override public void run() { sender.send(cmd, false); }
        });
    }

    private View shell(String label, final String command) {
        return pill(label, new Runnable() {
            @Override public void run() { sender.run(command); }
        });
    }

    private LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
            if (i > 0) lp.leftMargin = px(8);
            r.addView(views[i], lp);
        }
        return r;
    }

    private TextView pill(String label, final Runnable r) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(MainActivity.TEXT);
        b.setTextSize(14);
        b.setTypeface(MainActivity.MEDIUM);
        b.setGravity(Gravity.CENTER);
        b.setPadding(px(14), 0, px(14), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(16));
        bg.setColor(MainActivity.SURFACE_HI);
        b.setBackground(bg);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                r.run();
            }
        });
        return b;
    }

    private int px(float v) { return Math.round(v * dp); }
}
