package app.openremote;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.List;

/**
 * All launchable apps on the current device, with their real icons. Tap opens the app on
 * the device; hold pins or unpins it (pinned apps show on the main screen).
 */
public class AppsActivity extends Activity {
    private static final int COLS = 4;

    private Sender sender;
    private Device dev;
    private float dp;
    private LinearLayout list;
    private TextView status;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        sender = Sender.get(this);
        dev = sender.device();
        getWindow().setStatusBarColor(MainActivity.BG);
        getWindow().setNavigationBarColor(MainActivity.BG);

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(MainActivity.BG);
        final int side = px(16);
        root.setPadding(side, px(10), side, px(12));   // Android 13-: the insets listener never runs
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @SuppressWarnings("deprecation")
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                v.setPadding(side, px(10) + in.getSystemWindowInsetTop(), side, px(12) + in.getSystemWindowInsetBottom());
                return in.consumeSystemWindowInsets();
            }
        });

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(dev.title + " apps");
        title.setTextColor(MainActivity.TEXT);
        title.setTextSize(22);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(button("Refresh", new Runnable() {
            @Override public void run() { refresh(); }
        }), new LinearLayout.LayoutParams(-2, px(36)));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, px(36));
        cl.leftMargin = px(8);
        head.addView(button("Close", new Runnable() {
            @Override public void run() { finish(); }
        }), cl);
        root.addView(head, new LinearLayout.LayoutParams(-1, -2));

        status = new TextView(this);
        status.setTextColor(MainActivity.MUTED);
        status.setTextSize(12.5f);
        status.setText("Tap to open on the " + dev.title + "  ·  hold to pin or unpin");
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = px(6);
        sl.bottomMargin = px(10);
        root.addView(status, sl);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new FrameLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);

        render(TvAppStore.cached(this, dev));
        refresh();
    }

    @Override protected void onStart() { super.onStart(); sender.acquire(); }
    @Override protected void onStop() { super.onStop(); sender.releaseClient(); }

    private void refresh() {
        status.setText("Reading the app list…");
        final Device d = dev;
        sender.call(new Sender.IoCall<String>() {
            @Override public String call(Wire link) throws IOException {
                return TvAppStore.fetch(AppsActivity.this, d, link);
            }
        }, new Sender.Result<String>() {
            @Override public void done(String value, IOException error) {
                if (isFinishing()) return;
                if (error != null) {
                    status.setText("Couldn't read the list: " + error.getMessage());
                    return;
                }
                status.setText("Tap to open on the " + d.title + "  ·  hold to pin or unpin");
                render(TvAppStore.cached(AppsActivity.this, d));
            }
        });
    }

    private void render(List<TvAppStore.App> all) {
        list.removeAllViews();
        List<TvAppStore.App> pins = TvAppStore.pins(this, dev);
        if (!pins.isEmpty()) {
            section("Pinned");
            grid(pins);
        }
        section("All apps");
        if (all.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("No list yet. Wi-Fi has to reach the " + dev.title + ".");
            t.setTextColor(MainActivity.MUTED);
            list.addView(t);
        } else {
            grid(all);
        }
    }

    private void section(String name) {
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextColor(MainActivity.MUTED);
        t.setTextSize(13);
        t.setTypeface(MainActivity.MEDIUM);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = px(8);
        lp.bottomMargin = px(8);
        list.addView(t, lp);
    }

    private void grid(List<TvAppStore.App> apps) {
        LinearLayout row = null;
        for (int i = 0; i < apps.size(); i++) {
            if (i % COLS == 0) {
                row = new LinearLayout(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = px(14);
                list.addView(row, lp);
            }
            row.addView(tile(apps.get(i)), new LinearLayout.LayoutParams(0, -2, 1f));
        }
        if (row != null) {
            for (int i = apps.size() % COLS; i > 0 && i < COLS; i++) {
                row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            }
        }
    }

    private View tile(final TvAppStore.App app) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(px(4), px(6), px(4), px(6));
        boolean pinned = TvAppStore.isPinned(this, dev, app.pkg);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(14));
        bg.setColor(pinned ? MainActivity.SURFACE_HI : Color.TRANSPARENT);
        t.setBackground(bg);

        View iconView;
        if (app.icon != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(app.icon);
            iconView = iv;
        } else {
            TextView letter = new TextView(this);
            letter.setText(app.label.isEmpty() ? "?" : app.label.substring(0, 1).toUpperCase());
            letter.setTextColor(MainActivity.TEXT);
            letter.setTextSize(20);
            letter.setGravity(Gravity.CENTER);
            GradientDrawable lb = new GradientDrawable();
            lb.setCornerRadius(px(12));
            lb.setColor(MainActivity.SURFACE_HI);
            letter.setBackground(lb);
            iconView = letter;
        }
        t.addView(iconView, new LinearLayout.LayoutParams(px(52), px(52)));
        TextView name = new TextView(this);
        name.setText(app.label);
        name.setTextColor(MainActivity.TEXT);
        name.setTextSize(12);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
        nl.topMargin = px(6);
        t.addView(name, nl);

        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                Toast.makeText(AppsActivity.this, "Opening " + app.label, Toast.LENGTH_SHORT).show();
                sender.launch(app.command);
                finish();
            }
        });
        t.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                boolean now = TvAppStore.togglePin(AppsActivity.this, dev, app);
                Toast.makeText(AppsActivity.this, (now ? "Pinned " : "Unpinned ") + app.label, Toast.LENGTH_SHORT).show();
                render(TvAppStore.cached(AppsActivity.this, dev));
                return true;
            }
        });
        return t;
    }

    private TextView button(String label, final Runnable r) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(MainActivity.TEXT);
        b.setTextSize(13);
        b.setTypeface(MainActivity.MEDIUM);
        b.setGravity(Gravity.CENTER);
        b.setPadding(px(14), 0, px(14), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(18));
        bg.setColor(MainActivity.SURFACE);
        b.setBackground(bg);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { r.run(); }
        });
        return b;
    }

    private int px(float v) { return Math.round(v * dp); }
}
