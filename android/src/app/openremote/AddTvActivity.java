package app.openremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

/** Adds a TV: looks for it on the Wi-Fi, or takes an address, a TV file, or Bluetooth only. */
public class AddTvActivity extends Activity {
    private static final int REQ_FILE = 3;
    private static final String[] TYPES = {"androidtv", "samsung", "lg", "sony", "adb"};
    private static final String[] TYPE_NAMES = {"Android TV or Google TV", "Samsung", "LG", "Sony with IP control", "Android box with network debugging"};

    private LinearLayout found;
    private TextView status;
    private ProgressBar busy;
    private boolean scanning;
    private float dp;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(MainActivity.BG);
        getWindow().setNavigationBarColor(MainActivity.BG);

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(16), px(12), px(16), px(12));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Add a TV", 22, MainActivity.TEXT);
        title.setTypeface(MainActivity.MEDIUM);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        busy = new ProgressBar(this);
        head.addView(busy, new LinearLayout.LayoutParams(px(28), px(28)));
        root.addView(head, new LinearLayout.LayoutParams(-1, px(44)));
        status = text("", 14, MainActivity.MUTED);
        root.addView(status, gap(4));

        found = new LinearLayout(this);
        found.setOrientation(LinearLayout.VERTICAL);
        root.addView(found, gap(8));
        root.addView(item("Search again", null, this::scan), gap(8));

        TextView other = text("Not in the list?", 14, MainActivity.MUTED);
        root.addView(other, gap(24));
        root.addView(item("Type its address", "For a TV on another part of the network", this::byAddress), gap(8));
        root.addView(item("Open a TV file", "Made by the Open Remote skill, or shared by someone with the same TV", this::openFile), gap(8));
        if (BtHid.supported(this))
            root.addView(item("Bluetooth only", "For an Android TV or box without Wi-Fi control", this::bluetoothOnly), gap(8));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(MainActivity.BG);
        scroll.addView(root);
        scroll.setOnApplyWindowInsetsListener((v, in) -> {
            v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(), in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            return in.consumeSystemWindowInsets();
        });
        setContentView(scroll);
        scan();
    }

    private int px(float v) { return Math.round(v * dp); }

    private LinearLayout.LayoutParams gap(int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.topMargin = px(top);
        return l;
    }

    private TextView text(String s, float size, int colour) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(colour);
        return t;
    }

    /** @param r null = only information, not tappable */
    private View item(String name, String note, final Runnable r) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setMinimumHeight(px(56));
        l.setPadding(px(16), px(10), px(16), px(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(14));
        if (r == null) bg.setStroke(px(1), MainActivity.LINE); else bg.setColor(MainActivity.SURFACE);
        l.setBackground(bg);
        l.addView(text(name, 16, r == null ? MainActivity.MUTED : MainActivity.TEXT));
        if (note != null) l.addView(text(note, 13, MainActivity.MUTED));
        if (r != null) l.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); r.run(); });
        return l;
    }

    private void scan() {
        if (scanning) return;
        found.removeAllViews();
        final String me = Finder.myAddress();
        if (me == null) {
            busy.setVisibility(View.INVISIBLE);
            status.setText("This phone is not on Wi-Fi. Join the same Wi-Fi as the TV, then search again.");
            return;
        }
        scanning = true;
        busy.setVisibility(View.VISIBLE);
        status.setText("Looking for TVs on this Wi-Fi\u2026");
        new Thread(() -> {
            List<Finder.Found> l;
            try { l = Finder.scan(me); } catch (InterruptedException e) { l = Collections.emptyList(); }
            final List<Finder.Found> all = l;
            runOnUiThread(() -> {
                scanning = false;
                if (isDestroyed()) return;
                busy.setVisibility(View.INVISIBLE);
                status.setText(all.isEmpty() ? "Nothing found. Is the TV on, and on the same Wi-Fi as this phone?" : "Tap your TV");
                for (final Finder.Found f : all)
                    found.addView(item(f.name, f.ip + "  \u00b7  " + f.note, f.driver == null ? null : () -> name(f.driver, f.ip, f.name)), gap(8));
            });
        }, "scan").start();
    }

    private AlertDialog.Builder dialog(String title) {
        return new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(title);
    }

    private interface Got { void text(String s); }

    private void ask(String title, String start, int type, final Got got) {
        final EditText in = new EditText(this);
        in.setSingleLine(true);
        in.setInputType(type);
        in.setText(start);
        in.setSelection(in.getText().length());
        FrameLayout box = new FrameLayout(this);
        box.setPadding(px(22), px(8), px(22), 0);
        box.addView(in);
        dialog(title).setView(box).setNegativeButton("Cancel", null)
                .setPositiveButton("Next", (d, w) -> got.text(in.getText().toString().trim())).show();
    }

    private void fail(String why) { dialog("That did not work").setMessage(why).setPositiveButton("OK", null).show(); }

    private void byAddress() {
        ask("Address of the TV", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, host -> {
            if (!Device.validHost(host)) { fail("An address looks like 192.168.1.50. The TV shows it in its network settings."); return; }
            dialog("What kind of TV is it?").setItems(TYPE_NAMES, (d, i) -> name(TYPES[i], host, i == 0 || i == 4 ? "TV" : TYPE_NAMES[i].split(" ")[0] + " TV")).show();
        });
    }

    private void name(final String driver, final String host, String suggestion) {
        ask("Name for this TV", suggestion, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, n -> {
            String name = n.isEmpty() ? suggestion : n;
            try {
                JSONObject o = new JSONObject().put("format", 1).put("id", Tvs.freeId(this, name)).put("name", name)
                        .put("wifi", new JSONObject().put("driver", driver).put("host", host));
                // Android devices also take the phone as a Bluetooth remote.
                if (driver.equals("androidtv") || driver.equals("adb")) o.put("bluetooth", new JSONObject());
                final Device d = new Device(o.toString());
                Pairing.start(this, d, host, ok -> { if (ok) add(d); else Wires.forget(this, d); });
            } catch (JSONException e) {
                fail(e.getMessage());
            }
        });
    }

    private void bluetoothOnly() {
        ask("Name for this TV", "TV", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, n -> {
            String name = n.isEmpty() ? "TV" : n;
            try {
                add(new Device(new JSONObject().put("format", 1).put("id", Tvs.freeId(this, name)).put("name", name)
                        .put("bluetooth", new JSONObject()).toString()));
            } catch (JSONException e) { fail(e.getMessage()); }
        });
    }

    private void openFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try { startActivityForResult(i, REQ_FILE); } catch (RuntimeException e) { fail("This phone has no file picker"); }
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_FILE || result != RESULT_OK || data == null || data.getData() == null) return;
        try (InputStream in = getContentResolver().openInputStream(data.getData())) {
            Device d = new Device(Tvs.read(in));
            // A shared file must not replace a TV that is already here, nor take over its pairing.
            String free = Tvs.freeId(this, d.id);
            if (!free.equals(d.id)) d = new Device(new JSONObject(d.json.toString()).put("id", free).toString());
            final Device tv = d;
            if (!tv.hasWifi()) { add(tv); return; }
            // Shared files carry somebody else's address.
            ask("Address of the " + tv.title, tv.fileHost(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, host -> {
                if (!Device.validHost(host)) { fail("An address looks like 192.168.1.50."); return; }
                try {
                    JSONObject o = new JSONObject(tv.json.toString());
                    o.getJSONObject("wifi").put("host", host);
                    final Device at = new Device(o.toString());
                    Pairing.start(this, at, host, ok -> { if (ok || at.ir != null || at.hasBt) add(at); });
                } catch (JSONException e) { fail(e.getMessage()); }
            });
        } catch (IOException | JSONException e) {
            fail("This is not a TV file Open Remote can use: " + e.getMessage());
        }
    }

    private void add(Device d) {
        try {
            Tvs.save(this, d);
            Sender.get(this).setDevice(Tvs.byId(this, d.id));
            finish();
        } catch (IOException e) { fail("The phone could not save it: " + e.getMessage()); }
    }
}
