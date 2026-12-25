package app.openremote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * A small remote that floats over other apps: drag it by its title, "–" folds it into a
 * bubble, "×" closes it. Runs as a foreground service so the phone keeps its network (and
 * the Wi-Fi link) while another app is in front. Needs "Display over other apps".
 */
public class FloatService extends Service implements KeyHost {
    static final String ACTION_STOP = "app.openremote.STOP_FLOAT";
    private static final String CHANNEL = "float";
    private static final long REPEAT_DELAY_MS = 350, REPEAT_EVERY_MS = 160;

    private static boolean running;

    static boolean isRunning() { return running; }

    static void start(Context c) {
        if (!Settings.canDrawOverlays(c)) {
            Toast.makeText(c, "Allow \"Display over other apps\" for Remote first", Toast.LENGTH_LONG).show();
            c.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + c.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        c.startForegroundService(new Intent(c, FloatService.class));
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private Sender sender;
    private float dp;
    private View panel, bubble;
    private WindowManager.LayoutParams panelLp, bubbleLp;
    private TextView title, linkText;
    private LinkDot linkDot;
    private int heldCmd = -1;
    private long lastHint;

    private final Runnable repeatTick = new Runnable() {
        @Override public void run() {
            if (heldCmd < 0) return;
            sender.send(heldCmd, true);
            ui.postDelayed(this, REPEAT_EVERY_MS);
        }
    };

    private final Sender.Listener listener = new Sender.Listener() {
        @Override public void onState(int s) { refreshLink(); }
        @Override public void onHint(String msg) { hint(msg); }
        @Override public void onSent(int route) { if (linkDot != null) linkDot.pulse(); }
        @Override public void onDevice(Device d) { if (title != null) title.setText(d.title + " ▾"); refreshLink(); }
    };

    /** The connection in use, beside the title (green = working, red = nothing connected). */
    private void refreshLink() {
        if (linkText == null) return;
        int r = sender.route();
        linkText.setText(r == Sender.LINK_WIFI ? "Wi-Fi" : r == Sender.LINK_BT ? "BT" : r == Sender.LINK_IR ? "IR" : "Off");
        boolean trying = r == Sender.LINK_WIFI && sender.wifiState() != Sender.STATE_OK;
        linkDot.color(r == LinkPolicy.NONE ? MainActivity.POWER_RED : trying ? MainActivity.AMBER : MainActivity.OK_GREEN);
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (panel != null) return START_NOT_STICKY;   // already showing
        startInForeground();
        running = true;
        dp = getResources().getDisplayMetrics().density;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        sender = Sender.get(this);
        sender.addListener(listener);
        sender.acquire();
        buildPanel();
        buildBubble();
        wm.addView(panel, panelLp);
        return START_NOT_STICKY;
    }

    private void startInForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Floating remote", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, FloatService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 2,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(getResources().getIdentifier("ic_tile_power", "drawable", getPackageName()))
                .setContentTitle("Floating remote is on")
                .setContentText("Tap to open Remote")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Close", stop).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    // ------------------------------------------------------------------ windows

    private WindowManager.LayoutParams overlayLp(int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    private void buildPanel() {
        int w = px(168);
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(px(8), px(6), px(8), px(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(MainActivity.BG);
        bg.setCornerRadius(px(18));
        bg.setStroke(px(1), MainActivity.LINE);
        p.setBackground(bg);
        p.setElevation(px(8));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        title = new TextView(this);
        title.setText(Sender.get(this).device().title + " ▾");
        title.setTextColor(MainActivity.TEXT);
        title.setTextSize(13);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine(true);
        head.addView(title, new LinearLayout.LayoutParams(0, px(32), 1f));
        title.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(headButton("–", new Runnable() {
            @Override public void run() { collapse(); }
        }), new LinearLayout.LayoutParams(px(30), px(32)));
        head.addView(headButton("×", new Runnable() {
            @Override public void run() { stopSelf(); }
        }), new LinearLayout.LayoutParams(px(30), px(32)));
        p.addView(head, new LinearLayout.LayoutParams(-1, px(32)));

        // tap the title: next device; drag the title: move the panel
        DragTap drag = new DragTap(new Runnable() {
            @Override public void run() {
                java.util.List<Device> all = Tvs.all(FloatService.this);
                if (all.isEmpty()) return;
                sender.setDevice(all.get((all.indexOf(sender.device()) + 1) % all.size()));
                hint(sender.device().title);
            }
        }, true);
        title.setOnTouchListener(drag);

        LinearLayout status = new LinearLayout(this);
        status.setGravity(Gravity.CENTER_VERTICAL);
        linkDot = new LinkDot(this);
        linkText = new TextView(this);
        linkText.setTextColor(MainActivity.MUTED);
        linkText.setTextSize(12);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(px(18), px(18));
        dl.leftMargin = -px(5);
        status.addView(linkDot, dl);
        status.addView(linkText);
        p.addView(status, new LinearLayout.LayoutParams(-1, px(20)));
        refreshLink();

        p.addView(new DPadView(this, 0.98f), new LinearLayout.LayoutParams(-1, px(150)));
        LinearLayout.LayoutParams r1 = new LinearLayout.LayoutParams(-1, px(40));
        r1.topMargin = px(8);
        p.addView(row(key(MainActivity.BACK, Icons.BACK), key(MainActivity.HOME, Icons.HOME),
                key(MainActivity.MUTE, Icons.MUTE)), r1);
        LinearLayout.LayoutParams r2 = new LinearLayout.LayoutParams(-1, px(40));
        r2.topMargin = px(6);
        KeyView volDn = new KeyView(this, MainActivity.VOL_DOWN, true).label("−").color(MainActivity.SURFACE).pill();
        KeyView volUp = new KeyView(this, MainActivity.VOL_UP, true).label("+").color(MainActivity.SURFACE).pill();
        volDn.textSize(18);
        volUp.textSize(18);
        p.addView(row(volDn, key(MainActivity.PLAY_PAUSE, Icons.PLAY_PAUSE), volUp), r2);
        panel = p;
        panelLp = overlayLp(w, -2);
        panelLp.x = getResources().getDisplayMetrics().widthPixels - w - px(12);
        panelLp.y = px(160);
    }

    private void buildBubble() {
        TextView b = new TextView(this);
        b.setText("R");
        b.setTextColor(MainActivity.TEXT);
        b.setTextSize(18);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(MainActivity.BG);
        bg.setStroke(px(2), MainActivity.ACCENT);
        b.setBackground(bg);
        b.setElevation(px(8));
        b.setOnTouchListener(new DragTap(new Runnable() {
            @Override public void run() { expand(); }
        }, false));
        bubble = b;
        bubbleLp = overlayLp(px(52), px(52));
    }

    private void collapse() {
        release();
        bubbleLp.x = panelLp.x + px(168) - px(52);
        bubbleLp.y = panelLp.y;
        wm.removeView(panel);
        wm.addView(bubble, bubbleLp);
    }

    private void expand() {
        panelLp.x = Math.max(0, bubbleLp.x + px(52) - px(168));
        panelLp.y = bubbleLp.y;
        wm.removeView(bubble);
        wm.addView(panel, panelLp);
    }

    /** Drags the window it belongs to (panel or bubble); a touch that doesn't move is a tap. */
    private final class DragTap implements View.OnTouchListener {
        private final Runnable onTap;
        private final boolean movesPanel;
        private float rawX, rawY;
        private int startX, startY;
        private boolean moved;

        DragTap(Runnable onTap, boolean movesPanel) {
            this.onTap = onTap;
            this.movesPanel = movesPanel;
        }

        @Override public boolean onTouch(View v, MotionEvent e) {
            WindowManager.LayoutParams lp = movesPanel ? panelLp : bubbleLp;
            View win = movesPanel ? panel : bubble;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    rawX = e.getRawX();
                    rawY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - rawX, dy = e.getRawY() - rawY;
                    if (!moved && Math.hypot(dx, dy) > 8 * dp) moved = true;
                    if (moved) {
                        lp.x = startX + Math.round(dx);
                        lp.y = startY + Math.round(dy);
                        wm.updateViewLayout(win, lp);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        onTap.run();
                    }
                    return true;
            }
            return false;
        }
    }

    private View headButton(String label, final Runnable r) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(MainActivity.MUTED);
        t.setTextSize(18);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { r.run(); }
        });
        return t;
    }

    private KeyView key(int cmd, int icon) {
        return new KeyView(this, cmd, false).icon(icon).color(MainActivity.SURFACE).pill().iconSize(0.5f);
    }

    private LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
            if (i > 0) lp.leftMargin = px(6);
            r.addView(views[i], lp);
        }
        return r;
    }

    // ------------------------------------------------------------------ KeyHost

    @Override public Context ctx() { return this; }

    /** Non-repeating keys wait for release: a tap sends the key, a hold sends a long press. */
    private boolean okPending;
    private int okCmd;
    private View okView;
    private final Runnable okHold = new Runnable() {
        @Override public void run() {
            if (!okPending) return;
            okPending = false;
            if (okView != null) okView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            sender.sendHold(okCmd);
        }
    };

    @Override public void press(View v, int cmd, boolean repeats) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        ui.removeCallbacks(repeatTick);
        if (!repeats) {
            ui.removeCallbacks(okHold);
            okView = v;
            okCmd = cmd;
            okPending = true;
            ui.postDelayed(okHold, 500);
            return;
        }
        heldCmd = cmd;
        sender.send(cmd, false);
        if (repeats) ui.postDelayed(repeatTick, REPEAT_DELAY_MS);
    }

    @Override public void release() {
        if (okPending) {
            okPending = false;
            ui.removeCallbacks(okHold);
            sender.send(okCmd, false);
        }
        heldCmd = -1;
        ui.removeCallbacks(repeatTick);
    }

    @Override public void tap(View v, int cmd, int haptic) {
        v.performHapticFeedback(haptic);
        sender.send(cmd, false);
    }

    @Override public void hint(String msg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastHint < 1500) return;
        lastHint = now;
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    @Override public void mouse(int dx, int dy, int wheel, int click) {
        sender.mouse(dx, dy, wheel, click);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        running = false;
        release();
        if (sender != null) {
            sender.removeListener(listener);
            sender.releaseClient();
        }
        for (View v : new View[]{panel, bubble}) {
            if (v != null && v.getParent() != null) wm.removeView(v);
        }
        panel = bubble = null;
    }

    private int px(float v) { return Math.round(v * dp); }
}
