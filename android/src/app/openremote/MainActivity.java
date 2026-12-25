package app.openremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.provider.Settings;
import android.widget.HorizontalScrollView;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The remote. It builds itself for the TV in use ({@link Device}): a key is only on screen when the
 * TV and this phone have a connection that can carry it. Sending is in {@link Sender}.
 */
public class MainActivity extends Activity implements KeyHost {

    private static final long REPEAT_DELAY_MS = 350;   // hold this long before auto-repeat starts
    private static final long REPEAT_EVERY_MS = 160;   // then one frame this often
    private static final long VOLUME_KEY_GAP_MS = 140; // phone volume-button repeat throttle
    // Key ids used by the views. The names for TV files are in {@link Keys}.
    static final int POWER = 0x00, MUTE = 0x01, OK = 0x10, LEFT = 0x11, RIGHT = 0x12, UP = 0x13, DOWN = 0x14;
    static final int EXIT = 0x15, INFO = 0x16, MENU = 0x40, BACK = 0x44, HOME = 0x45, SOURCE = 0x43;
    static final int VOL_UP = 0x48, VOL_DOWN = 0x49, CH_UP = 0x4A, CH_DOWN = 0x4B;
    static final int RED = 0x5A, GREEN = 0x5C, YELLOW = 0x5D, BLUE = 0x5E;
    static final int PLAY_PAUSE = 0x52, REWIND = 0x54, FFWD = 0x55, NEXT = 0x58, STOP = 0x62, PREV = 0x63;
    static final int CAPTIONS = 0x75, SETTINGS = 0x100;
    static final int[] DIGITS = {0x42, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B, 0x0C, 0x0D};

    // Palette
    static final int BG = Color.parseColor("#0D0F13");
    static final int SURFACE = Color.parseColor("#1A1D24");
    static final int SURFACE_HI = Color.parseColor("#262A33");
    static final int LINE = Color.parseColor("#2E333D");
    static final int TEXT = Color.parseColor("#ECEEF2");
    static final int MUTED = Color.parseColor("#8B93A1");
    static final int ACCENT = Color.parseColor("#4C8DFF");
    static final int POWER_RED = Color.parseColor("#E5484D");
    static final int OK_GREEN = Color.parseColor("#3DD68C");
    static final int AMBER = Color.parseColor("#F5A524");

    static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private final Handler ui = new Handler();
    private float dp;
    private Sender sender;
    private Device dev = Device.NONE;   // mirrors sender.device() for the UI

    private final Sender.Listener listener = new Sender.Listener() {
        @Override public void onState(int s) { refreshStatus(); }
        @Override public void onHint(String msg) { hint(msg); }
        @Override public void onSent(int route) { pulse(route); }
        @Override public void onDevice(Device d) { showDevice(d, true); }
        @Override public void onMute(Boolean m) { refreshMute(m); }
    };

    private View segIr, segWifi, segBt;
    private LinkDot irDot, wifiDot, btDot;
    private TextView titleText, addrText, hintText;
    private View appsBtn, screenBtn;
    private FrameLayout body, appsRow;
    private View links, floatBtn;
    /** Closes the "more keys" panel, or null when it is closed. */
    private Runnable closeMore;
    private PowerOverlay powerOverlay;
    private KeyView powerKey;

    /** Power key behaviour for the device on screen. */
    private void configurePower(Device d) {
        if (powerKey == null) return;
        powerKey.setVisibility(sender.can(POWER) ? View.VISIBLE : View.GONE);
        if (d.power == Device.POWER_MENU) {
            powerKey.tapOrHold(800, new Runnable() {
                @Override public void run() {
                    powerKey.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    sender.powerMenu();
                }
            });
            powerKey.setContentDescription("Power: tap to sleep or wake, hold for the power menu");
        } else if (d.power == Device.TAP) {
            powerKey.holdToFire(0);
            powerKey.setContentDescription("Power");
        } else {
            powerKey.holdToFire(700);
            powerKey.setContentDescription("Power, hold");
        }
        powerKey.invalidate();
    }

    private String powerHint(Device d) {
        if (d == Device.NONE) return "Tap the name to add one";
        if (d.power == Device.POWER_MENU) return "Hold Power for the power menu";
        return d.power == Device.TAP ? "Tap Power to turn the TV off" : "Hold Power to turn the TV off";
    }
    private final java.util.List<KeyView> muteKeys = new java.util.ArrayList<>();
    private final Runnable mutePoll = new Runnable() {
        @Override public void run() {
            sender.refreshMute();
            ui.postDelayed(this, 5000);
        }
    };

    private int heldCmd = -1;
    private static final long HOME_HOLD_MS = 500;
    /** A non-repeating key waiting to see whether it is a tap (sent on release) or a hold (long press). */
    private int holdPendingCmd = -1;
    private View homeHoldView;
    private final Runnable homeHold = new Runnable() {
        @Override public void run() {
            int cmd = holdPendingCmd;
            if (cmd < 0) return;
            holdPendingCmd = -1;
            if (homeHoldView != null) homeHoldView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            sender.sendHold(cmd);
        }
    };
    private long lastVolumeKey;
    private long lastHint;
    private final Runnable repeatTick = new Runnable() {
        @Override public void run() {
            if (heldCmd < 0) return;
            send(heldCmd, true);
            ui.postDelayed(this, REPEAT_EVERY_MS);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dp = getResources().getDisplayMetrics().density;
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);

        sender = Sender.get(this);
        sender.addListener(listener);
        dev = sender.device();

        setContentView(buildUi());
        showDevice(dev, false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        sender.removeListener(listener);
    }

    @Override public Context ctx() { return this; }

    private boolean wifiOn() { return sender.wifiOn(); }

    @Override
    protected void onStart() {
        super.onStart();
        sender.acquire();
        if (dev != sender.device()) showDevice(sender.device(), false);
        refreshStatus();
        refreshPins();
        ui.removeCallbacks(mutePoll);
        ui.postDelayed(mutePoll, 800);
    }

    private SharedPreferences prefs() {
        return sender.prefs();
    }

    // ---------------------------------------------------------------- sending (see Sender)

    private void send(int cmd, boolean isRepeat) {
        sender.send(cmd, isRepeat);
    }

    @Override public void mouse(int dx, int dy, int wheel, int click) {
        sender.mouse(dx, dy, wheel, click);
    }

    private static final int REQ_SPEECH = 7;

    private void voiceInput() {
        if (!canTypeOrSay()) return;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Say what to type on the " + dev.title);
        if (getPackageManager().queryIntentActivities(i, 0).isEmpty()) {
            // No speech app (Google app missing or disabled): the keyboard's own mic may still work.
            hint("No speech app on this phone: type instead");
            keyboardInput();
            return;
        }
        try {
            startActivityForResult(i, REQ_SPEECH);
        } catch (ActivityNotFoundException e) {
            hint("No speech recognizer on this phone");
        }
    }

    /** Typing needs Bluetooth mode or a Wi-Fi device; says why when it can't. */
    private boolean canTypeOrSay() {
        if (sender.canType()) return true;
        hint("The " + dev.title + " takes typing over Bluetooth only");
        return false;
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_BT_ON) {
            if (result == RESULT_OK && sender.link() != Sender.LINK_BT) setLink(Sender.LINK_BT);
            return;
        }
        if (req != REQ_SPEECH || result != RESULT_OK || data == null) return;
        ArrayList<String> said = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (said != null && !said.isEmpty()) {
            hint("Typing \u201c" + said.get(0) + "\u201d");
            typeText(said.get(0), true);
        }
    }

    private static final String PREF_TYPE_MODE = "type_mode";   // 0 live, 1 type and send

    /**
     * Typing window. "Live" sends every letter (and Delete) the moment it is
     * typed; "Type & send" sends the whole text at once. Enter goes to the TV in both.
     */
    private void keyboardInput() {
        if (!canTypeOrSay()) return;
        final int[] mode = {prefs().getInt(PREF_TYPE_MODE, 0) == 1 ? 1 : 0};
        final boolean[] quiet = {false};   // set while the app itself changes the box

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(20), px(6), px(20), 0);

        LinearLayout seg = new LinearLayout(this);
        seg.setPadding(px(3), px(3), px(3), px(3));
        GradientDrawable sb = new GradientDrawable();
        sb.setColor(BG);
        sb.setCornerRadius(px(11));
        seg.setBackground(sb);
        final TextView tLive = modeSeg("Live"), tSend = modeSeg("Type & send");
        seg.addView(tLive, new LinearLayout.LayoutParams(0, -1, 1f));
        seg.addView(tSend, new LinearLayout.LayoutParams(0, -1, 1f));
        box.addView(seg, new LinearLayout.LayoutParams(-1, px(38)));

        final TextView help = new TextView(this);
        help.setTextColor(MUTED);
        help.setTextSize(12.5f);
        help.setPadding(px(2), px(8), px(2), px(2));
        box.addView(help);

        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setHint("Text for the " + dev.title);
        box.addView(input, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout keys = new LinearLayout(this);
        keys.setPadding(0, px(6), 0, 0);
        final KeyView del = new KeyView(this, KeyView.NO_IR, false).label("⌫  Delete").inline().color(SURFACE_HI);
        final KeyView enter = new KeyView(this, KeyView.NO_IR, false).label("Enter").inline().color(SURFACE_HI);
        final KeyView send = new KeyView(this, KeyView.NO_IR, false).label("Send").inline().color(ACCENT);
        final KeyView sendEnter = new KeyView(this, KeyView.NO_IR, false).label("Send + Enter").inline().color(SURFACE_HI);
        for (KeyView k : new KeyView[]{del, enter, send, sendEnter}) k.textSize(13.5f);
        keys.addView(del, new LinearLayout.LayoutParams(0, px(42), 1f));
        LinearLayout.LayoutParams g = new LinearLayout.LayoutParams(0, px(42), 1f);
        g.leftMargin = px(8);
        keys.addView(enter, g);
        keys.addView(send, new LinearLayout.LayoutParams(0, px(42), 1f));
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(0, px(42), 1.4f);
        g2.leftMargin = px(8);
        keys.addView(sendEnter, g2);
        box.addView(keys);

        final Runnable clear = new Runnable() {
            @Override public void run() {
                quiet[0] = true;
                input.setText("");
                quiet[0] = false;
            }
        };
        final Runnable style = new Runnable() {
            @Override public void run() {
                boolean live = mode[0] == 0;
                styleModeSeg(tLive, live);
                styleModeSeg(tSend, !live);
                help.setText(live ? "Every letter appears on the " + dev.title + " as you type."
                        : "Type, then send it all at once.");
                del.setVisibility(live ? View.VISIBLE : View.GONE);
                enter.setVisibility(live ? View.VISIBLE : View.GONE);
                send.setVisibility(live ? View.GONE : View.VISIBLE);
                sendEnter.setVisibility(live ? View.GONE : View.VISIBLE);
            }
        };
        View.OnClickListener pick = new View.OnClickListener() {
            @Override public void onClick(View v) {
                mode[0] = v == tLive ? 0 : 1;
                prefs().edit().putInt(PREF_TYPE_MODE, mode[0]).apply();
                clear.run();
                style.run();
            }
        };
        tLive.setOnClickListener(pick);
        tSend.setOnClickListener(pick);
        style.run();

        // Live: send the difference between the old and new text (also handles autocorrect).
        input.addTextChangedListener(new android.text.TextWatcher() {
            private String before = "";
            @Override public void beforeTextChanged(CharSequence c, int st, int n, int a2) { before = c.toString(); }
            @Override public void onTextChanged(CharSequence c, int st, int b2, int n) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                if (quiet[0] || mode[0] != 0) return;
                String now = e.toString();
                int p = 0;
                while (p < before.length() && p < now.length() && before.charAt(p) == now.charAt(p)) p++;
                for (int i = p; i < before.length(); i++) sender.typeKey(67);
                if (p < now.length()) sender.typeChars(now.substring(p));
            }
        });
        // Delete on an empty box still deletes on the TV.
        input.setOnKeyListener(new View.OnKeyListener() {
            @Override public boolean onKey(View v, int code, KeyEvent ev) {
                if (mode[0] == 0 && code == KeyEvent.KEYCODE_DEL && ev.getAction() == KeyEvent.ACTION_DOWN
                        && input.getText().length() == 0) {
                    sender.typeKey(67);
                    return true;
                }
                return false;
            }
        });
        final Runnable sendAll = new Runnable() {
            @Override public void run() {
                String t = input.getText().toString();
                if (!t.isEmpty()) sender.typeChars(t);
                clear.run();
            }
        };
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int action, KeyEvent ev) {
                if (mode[0] == 1) sendAll.run(); else clear.run();
                sender.typeKey(66);
                return true;
            }
        });
        del.onTap(new Runnable() {
            @Override public void run() {
                String t = input.getText().toString();
                if (t.isEmpty()) sender.typeKey(67);
                else input.setText(t.substring(0, t.length() - 1));   // the watcher sends the Delete
                input.setSelection(input.getText().length());
            }
        });
        enter.onTap(new Runnable() {
            @Override public void run() { clear.run(); sender.typeKey(66); }
        });
        send.onTap(sendAll);
        sendEnter.onTap(new Runnable() {
            @Override public void run() { sendAll.run(); sender.typeKey(66); }
        });

        final AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Type on the " + dev.title)
                .setView(box)
                .setPositiveButton("Done", null)
                .create();
        d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
        input.requestFocus();
    }

    private void typeText(String t, boolean enter) {
        sender.typeText(t, enter);
    }

    private void launchApp(String label, String open) {
        hint("Opening " + label);
        sender.launch(open);
    }

    /** Key down: send, and keep sending while held when the key repeats. */
    @Override public void press(View v, int cmd, boolean repeats) {
        if (cmd == POWER) {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            sender.power();
            return;
        }
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        ui.removeCallbacks(repeatTick);
        if (!repeats) {
            // Every key that doesn't auto-repeat: tap = the key on release; hold = long press
            // (on many TVs: Home = recent apps, OK = options), like the TV's own remote.
            // Arrows, volume and seek keys repeat while held instead.
            ui.removeCallbacks(homeHold);
            homeHoldView = v;
            holdPendingCmd = cmd;
            ui.postDelayed(homeHold, HOME_HOLD_MS);
            return;
        }
        heldCmd = cmd;
        send(cmd, false);
        if (repeats) ui.postDelayed(repeatTick, REPEAT_DELAY_MS);
    }

    /** Single shot (swipe pad steps and taps). */
    @Override public void tap(View v, int cmd, int haptic) {
        v.performHapticFeedback(haptic);
        send(cmd, false);
    }

    /** Key up / cancel. */
    @Override public void release() {
        if (holdPendingCmd >= 0) {
            int cmd = holdPendingCmd;
            holdPendingCmd = -1;
            ui.removeCallbacks(homeHold);
            send(cmd, false);
        }
        heldCmd = -1;
        ui.removeCallbacks(repeatTick);
    }

    @Override public void hint(String msg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastHint < 1500) return;
        lastHint = now;
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void pulse(int route) {
        if (irDot == null) return;
        (route == Sender.LINK_IR ? irDot : route == Sender.LINK_BT ? btDot : wifiDot).pulse();
    }

    // Phone volume buttons drive the TV volume while the app is open.
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            long now = SystemClock.uptimeMillis();
            boolean repeat = event.getRepeatCount() > 0;
            if (!repeat || now - lastVolumeKey >= VOLUME_KEY_GAP_MS) {
                lastVolumeKey = now;
                send(keyCode == KeyEvent.KEYCODE_VOLUME_UP ? VOL_UP : VOL_DOWN, repeat);
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) return true;
        return super.onKeyUp(keyCode, event);
    }

    // ---------------------------------------------------------------- status / link

    /** What the Bluetooth connection is doing, in words. */
    private String btLine() {
        String name = sender.bt().hostName();
        String n = name != null ? name : "Bluetooth";
        switch (sender.bt().state()) {
            case BtHid.CONNECTED: return n + "  connected";
            case BtHid.CONNECTING: case BtHid.STARTING: return n + "  connecting";
            case BtHid.NO_HOST: return "Hold BT to pick the TV";
            case BtHid.BUSY: return "Close the other remote app";
            case BtHid.BT_DISABLED: return "Bluetooth is off";
            case BtHid.NO_PERMISSION: return "Allow Nearby devices";
            case BtHid.UNSUPPORTED: return "Not supported on this phone";
            default: return n + "  not connected";
        }
    }

    /**
     * One dot per connection. Green = carrying the presses now, amber = connecting, red = down
     * (so something below it took over), grey = not needed.
     */
    private void refreshStatus() {
        if (segIr == null) return;
        boolean wifi = dev.hasWifi(), btCan = dev.hasBt && BtHid.supported(this);
        segWifi.setVisibility(wifi ? View.VISIBLE : View.GONE);
        segBt.setVisibility(btCan ? View.VISIBLE : View.GONE);
        segIr.setVisibility(sender.hasIr() ? View.VISIBLE : View.GONE);
        int mode = sender.link(), use = sender.route(), st = sender.wifiState(), bs = sender.bt().state();
        boolean auto = mode == Sender.LINK_AUTO, pinIr = mode == Sender.LINK_IR;
        styleSeg(segIr, use == Sender.LINK_IR, pinIr);
        styleSeg(segWifi, use == Sender.LINK_WIFI, mode == Sender.LINK_WIFI);
        styleSeg(segBt, use == Sender.LINK_BT, mode == Sender.LINK_BT);

        boolean wifiTried = auto || mode == Sender.LINK_WIFI;
        wifiDot.color(!wifiTried ? MUTED : st == Sender.STATE_OK ? OK_GREEN : st == Sender.STATE_FAILED ? POWER_RED : AMBER);
        boolean btTried = mode == Sender.LINK_BT || (auto && use != Sender.LINK_WIFI && (wifi || sender.btHost(dev) != null));
        btDot.color(!btTried ? MUTED : use == Sender.LINK_BT ? OK_GREEN
                : bs == BtHid.CONNECTING || bs == BtHid.STARTING ? AMBER : POWER_RED);
        irDot.color(use == Sender.LINK_IR ? OK_GREEN : use == LinkPolicy.NONE && !sender.hasIr() ? POWER_RED : MUTED);
        segIr.setContentDescription("IR" + (use == Sender.LINK_IR ? ", in use" : ""));
        segWifi.setContentDescription("Wi-Fi" + (use == Sender.LINK_WIFI ? ", in use" : st == Sender.STATE_FAILED ? ", not reachable" : ""));
        segBt.setContentDescription("Bluetooth" + (use == Sender.LINK_BT ? ", in use" : ""));

        String line, below = powerHint(dev);
        if (use == Sender.LINK_WIFI) {
            line = sender.host(dev);
        } else if (use == Sender.LINK_BT) {
            line = btLine();
        } else {
            line = use == Sender.LINK_IR ? "Sending by IR" : "Nothing connected";
            if (mode == Sender.LINK_BT) below = btLine();
            else if (use == Sender.LINK_IR) below = "Point the phone at the TV";
            else if (wifi && st == Sender.STATE_FAILED) {
                line = "TV not reachable";
                below = "Is it on, and on this Wi-Fi?";
            } else if (!wifi && btCan) below = btLine();
        }
        if (dev == Device.NONE) line = "Nothing to control";
        else if (sender.needsPairing() && use != Sender.LINK_WIFI) {
            line = "Not paired on Wi-Fi";
            below = "Tap here to pair";
        }
        addrText.setText(line);
        addrText.setTextColor(use == LinkPolicy.NONE ? 0xFFFF8A8E : MUTED);
        hintText.setText(below);
    }

    /** Filled = in use now. Blue outline = pinned by the user (automatic is off). */
    private void styleSeg(View seg, boolean on, boolean pinned) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(px(9));
        d.setColor(on ? SURFACE_HI : Color.TRANSPARENT);
        if (pinned) d.setStroke(px(1.5f), ACCENT);
        seg.setBackground(d);
        for (int i = 0; i < ((ViewGroup) seg).getChildCount(); i++) {
            View c = ((ViewGroup) seg).getChildAt(i);
            if (c instanceof TextView) ((TextView) c).setTextColor(on ? TEXT : MUTED);
        }
    }

    private static final int REQ_BT = 8, REQ_BT_ON = 9;

    /** Tap a connection to pin it; tap the pinned one to go back to automatic. */
    private void setLink(int l) {
        if (l == sender.link()) l = Sender.LINK_AUTO;
        if (l == Sender.LINK_BT) {
            if (!BtHid.hasPermission(this)) {
                requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_CONNECT,
                        android.Manifest.permission.BLUETOOTH_ADVERTISE}, REQ_BT);
                return;
            }
            android.bluetooth.BluetoothManager bm = (android.bluetooth.BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            if (bm != null && bm.getAdapter() != null && !bm.getAdapter().isEnabled()) {
                try {
                    startActivityForResult(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ON);
                } catch (RuntimeException e) {
                    hint("Turn Bluetooth on");
                }
                return;
            }
        }
        sender.setLink(l);
        refreshStatus();
        if (l == Sender.LINK_BT && sender.btHost(dev) == null) pickBtHost();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_BT) return;
        if (BtHid.hasPermission(this)) { if (sender.link() != Sender.LINK_BT) setLink(Sender.LINK_BT); }
        else hint("Bluetooth mode needs the Nearby devices permission");
    }

    /** Which paired Bluetooth device is this TV (or box). */
    @SuppressWarnings("MissingPermission")
    private void pickBtHost() {
        final Device d = dev;
        final android.bluetooth.BluetoothDevice[] all = sender.bt().bonded();
        // TVs, boxes and computers first; headphones, speakers and car kits last.
        java.util.Arrays.sort(all, new java.util.Comparator<android.bluetooth.BluetoothDevice>() {
            private int rank(android.bluetooth.BluetoothDevice b) {
                try {
                    android.bluetooth.BluetoothClass c = b.getBluetoothClass();
                    if (c == null) return 1;
                    int dc = c.getDeviceClass();
                    if (dc == android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER
                            || dc == android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_SET_TOP_BOX
                            || dc == android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR) return 0;
                    int m = c.getMajorDeviceClass();
                    return m == android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO
                            || m == android.bluetooth.BluetoothClass.Device.Major.PHONE
                            || m == android.bluetooth.BluetoothClass.Device.Major.PERIPHERAL
                            || m == android.bluetooth.BluetoothClass.Device.Major.WEARABLE ? 2 : 1;
                } catch (SecurityException e) {
                    return 1;
                }
            }
            @Override public int compare(android.bluetooth.BluetoothDevice a, android.bluetooth.BluetoothDevice b) {
                return rank(a) - rank(b);
            }
        });
        if (all.length == 0) {
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Pair the " + d.title + " first")
                    .setMessage("On the TV open Bluetooth settings (Remotes & accessories) and add this phone. "
                            + "Tap \u201cMake visible\u201d so the TV can find it.")
                    .setPositiveButton("Make visible", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface di, int w) { makeVisible(); }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        String saved = sender.btHost(d);
        String[] names = new String[all.length];
        int checked = -1;
        for (int i = 0; i < all.length; i++) {
            String n;
            try { n = all[i].getName(); } catch (SecurityException e) { n = null; }
            names[i] = (n != null ? n : all[i].getAddress());
            if (all[i].getAddress().equals(saved)) checked = i;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Which Bluetooth device is the " + d.title + "?")
                .setSingleChoiceItems(names, checked, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int which) {
                        di.dismiss();
                        sender.setBtHost(d, all[which].getAddress());
                        sender.startBt();
                        refreshStatus();
                    }
                })
                .setNeutralButton("Pair new", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) { makeVisible(); }
                })
                .show();
    }

    /** Lets the TV find the phone for two minutes (pair it from the TV's Bluetooth settings). */
    private void makeVisible() {
        sender.startBt();   // registered as a remote, so the TV sees a keyboard, not just a phone
        try {
            startActivity(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120));
        } catch (RuntimeException e) {
            hint("Open Bluetooth settings on the phone to make it visible");
        }
    }

    private void editHost() {
        final Device d = dev;
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(sender.host(d));
        input.setSelection(input.getText().length());
        FrameLayout box = new FrameLayout(this);
        box.setPadding(px(22), px(8), px(22), 0);
        box.addView(input);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(d.title + " network address")
                .setMessage("The IP address, from the network settings on the TV.")
                .setView(box)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int which) {
                        String host = input.getText().toString().trim();
                        if (!Device.validHost(host)) { hint("That is not an address"); return; }
                        sender.setHost(d, host);
                        refreshStatus();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pickDevice() {
        final java.util.List<Device> all = Tvs.all(this);
        if (all.isEmpty()) { addTv(); return; }
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) names[i] = all.get(i).title;
        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Control")
                .setSingleChoiceItems(names, all.indexOf(dev), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int which) {
                        di.dismiss();
                        if (!all.get(which).equals(dev)) sender.setDevice(all.get(which));
                    }
                })
                .setPositiveButton("Add a TV", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) { addTv(); }
                })
                .setNegativeButton("Remove " + dev.title, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) { removeTv(); }
                });
        b.show();
    }

    private void addTv() { startActivity(new Intent(this, AddTvActivity.class)); }

    private void removeTv() {
        final Device d = dev;
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Remove " + d.title + "?")
                .setMessage("Its pairing is forgotten too. You can add it again later.")
                .setPositiveButton("Remove", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) {
                        Tvs.remove(MainActivity.this, d);
                        sender.setDevice(Tvs.byId(MainActivity.this, ""));
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pairWifi() {
        final Device d = dev;
        Pairing.start(this, d, sender.host(d), new Pairing.Done() {
            @Override public void done(boolean ok) { if (ok && d.equals(sender.device())) sender.reload(); }
        });
    }

    /** Shows the layout for a device (the sender already has, or is about to get, the choice). */
    private void showDevice(Device d, boolean animate) {
        release();
        dev = d;
        titleText.setText(d.title + "  ▾");
        configurePower(d);
        appsBtn.setVisibility(sender.listsApps() ? View.VISIBLE : View.GONE);
        screenBtn.setVisibility(sender.canShowScreen() ? View.VISIBLE : View.GONE);
        links.setVisibility(d == Device.NONE ? View.INVISIBLE : View.VISIBLE);
        floatBtn.setVisibility(d == Device.NONE ? View.GONE : View.VISIBLE);
        muteKeys.clear();
        appsRow = null;
        closeMore = null;
        body.removeAllViews();
        View want = d == Device.NONE ? welcome() : remoteBody(d);
        body.addView(want, new FrameLayout.LayoutParams(-1, -1));
        if (animate) {
            want.setAlpha(0f);
            want.animate().alpha(1f).setDuration(170).start();
        } else {
            want.setAlpha(1f);
        }
        refreshStatus();
        refreshPins();
        refreshMute(sender.muted());
    }

    // ---------------------------------------------------------------- UI

    // colour = job (one dark tint + bright icon per group)
    static final int VOL_BG = 0xFF0F3D37, VOL_FG = 0xFF8FF0DC;
    static final int MEDIA_BG = 0xFF2A2150, MEDIA_FG = 0xFFD2C6FF, PLAY_BG = 0xFF4A3A92, PLAY_FG = 0xFFF1ECFF;
    static final int NAV_BG = 0xFF1C2E50, NAV_FG = 0xFFC4D6FF;
    static final int TOOL_BG = 0xFF43320F, TOOL_FG = 0xFFFFD27A;
    static final int MUTED_BG = 0xFF5A1F23, MUTED_FG = 0xFFFFB4B7;

    private View buildUi() {
        FrameLayout frame = new FrameLayout(this);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        final int side = px(16);
        // Default margins: on Android 13 and older the window already fits the system bars and
        // the insets listener below never runs.
        root.setPadding(side, px(6), side, px(8));
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @SuppressWarnings("deprecation")
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                v.setPadding(side + in.getSystemWindowInsetLeft(),
                        px(6) + in.getSystemWindowInsetTop(),
                        side + in.getSystemWindowInsetRight(),
                        px(8) + in.getSystemWindowInsetBottom());
                return in.consumeSystemWindowInsets();
            }
        });

        root.addView(header(), new LinearLayout.LayoutParams(-1, px(60)));
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, px(40));
        ll.topMargin = px(6);
        links = linkRow();
        root.addView(links, ll);
        space(root, 12);

        body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));

        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));
        powerOverlay = new PowerOverlay(this);
        frame.addView(powerOverlay, new FrameLayout.LayoutParams(-1, -1));
        return frame;
    }

    private View header() {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);

        // Title: tap picks the device.
        TextView title = new TextView(this);
        titleText = title;
        title.setTextColor(TEXT);
        title.setTextSize(22);
        title.setTypeface(MEDIUM);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setContentDescription("Choose the device");
        title.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                pickDevice();
            }
        });
        h.addView(title, new LinearLayout.LayoutParams(0, -1, 1f));

        appsBtn = headIcon(Icons.APPS, "Apps", new Runnable() {
            @Override public void run() { startActivity(new Intent(MainActivity.this, AppsActivity.class)); }
        });
        screenBtn = headIcon(Icons.SCREEN, "Screen", new Runnable() {
            @Override public void run() { startActivity(new Intent(MainActivity.this, ScreenActivity.class)); }
        });
        floatBtn = headIcon(Icons.FLOAT, "Float", new Runnable() {
            @Override public void run() {
                if (FloatService.isRunning()) {
                    startService(new Intent(MainActivity.this, FloatService.class).setAction(FloatService.ACTION_STOP));
                } else {
                    FloatService.start(MainActivity.this);
                    if (Settings.canDrawOverlays(MainActivity.this)) moveTaskToBack(true);
                }
            }
        });
        for (View v : new View[]{appsBtn, screenBtn, floatBtn}) h.addView(v, new LinearLayout.LayoutParams(px(54), px(56)));

        // Power (behaviour set in configurePower). The thumb hides the button, so hold progress
        // shows full screen.
        KeyView power = new KeyView(this, POWER, false).icon(Icons.POWER).color(POWER_RED).circle();
        powerKey = power;
        power.iconSize(0.44f);
        power.onHold(new KeyView.HoldListener() {
            @Override public void onHold(float p) {
                if (dev.power == Device.POWER_MENU) {
                    if (p < 0.25f) return;   // a tap: no overlay flash
                    powerOverlay.show("Power menu on the " + dev.title, p);
                    return;
                }
                powerOverlay.show((sender.wifiOn() && sender.wifiState() == Sender.STATE_OK ? "Turning off the " : "Power: ")
                        + dev.title, p);
            }
            @Override public void onHoldEnd(boolean fired) { powerOverlay.hide(); }
        });
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(px(52), px(52));
        pl.leftMargin = px(10);
        h.addView(power, pl);
        return h;
    }

    /** A connection's dot, with room around it for the pulse. */
    private LinkDot dot(View seg) {
        LinkDot d = new LinkDot(this);
        ((LinearLayout) seg).addView(d, new LinearLayout.LayoutParams(px(20), px(20)));
        return d;
    }

    /** Wi-Fi | BT | IR in order of priority (tap to pin), the address (hold to edit) and what Power does. */
    private View linkRow() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout seg = new LinearLayout(this);
        seg.setPadding(px(3), px(3), px(3), px(3));
        GradientDrawable sb = new GradientDrawable();
        sb.setColor(SURFACE);
        sb.setCornerRadius(px(12));
        seg.setBackground(sb);

        segIr = new LinearLayout(this);
        ((LinearLayout) segIr).setGravity(Gravity.CENTER);
        segIr.setPadding(px(5), 0, px(11), 0);
        irDot = dot(segIr);
        TextView segIrText = new TextView(this);
        segIrText.setText("IR");
        segIrText.setTextSize(13);
        ((LinearLayout) segIr).addView(segIrText);
        segIr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); setLink(Sender.LINK_IR); }
        });

        segWifi = new LinearLayout(this);
        ((LinearLayout) segWifi).setGravity(Gravity.CENTER);
        segWifi.setPadding(px(5), 0, px(11), 0);
        wifiDot = dot(segWifi);
        TextView wt = new TextView(this);
        wt.setText("Wi-Fi");
        wt.setTextSize(13);
        ((LinearLayout) segWifi).addView(wt);
        segWifi.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); setLink(Sender.LINK_WIFI); }
        });
        seg.addView(segWifi, new LinearLayout.LayoutParams(-2, -1));

        segBt = new LinearLayout(this);
        ((LinearLayout) segBt).setGravity(Gravity.CENTER);
        segBt.setPadding(px(5), 0, px(11), 0);
        btDot = dot(segBt);
        TextView btt = new TextView(this);
        btt.setText("BT");
        btt.setTextSize(13);
        ((LinearLayout) segBt).addView(btt);
        segBt.setContentDescription("Bluetooth");
        segBt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); setLink(Sender.LINK_BT); }
        });
        segBt.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                if (!BtHid.hasPermission(MainActivity.this)) return false;
                pickBtHost();
                return true;
            }
        });
        seg.addView(segBt, new LinearLayout.LayoutParams(-2, -1));
        seg.addView(segIr, new LinearLayout.LayoutParams(-2, -1));
        r.addView(seg, new LinearLayout.LayoutParams(-2, -1));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        addrText = new TextView(this);
        addrText.setTextSize(12.5f);
        addrText.setSingleLine(true);
        addrText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hintText = new TextView(this);
        hintText.setTextSize(12);
        hintText.setTextColor(0xFF6A7180);
        hintText.setSingleLine(true);
        hintText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(addrText);
        info.addView(hintText);
        info.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (sender.needsPairing()) pairWifi(); }
        });
        info.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                if (sender.btOn()) { pickBtHost(); return true; }
                if (!dev.hasWifi()) return false;
                editHost();
                return true;
            }
        });
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(0, -2, 1f);
        il.leftMargin = px(12);
        r.addView(info, il);
        return r;
    }

    private View headIcon(int icon, String label, final Runnable r) {
        KeyView k = new KeyView(this, KeyView.NO_IR, false).icon(icon).label(label).color(Color.TRANSPARENT);
        k.iconSize(0.40f);
        k.textSize(11);
        k.onTap(r);
        return k;
    }

    // ---- the remote: app icons, touchpad / air mouse / arrows, media, volume, Back / Home / Menu / More

    private View welcome() {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        TextView t = new TextView(this);
        t.setText("Add your TV");
        t.setTextColor(TEXT);
        t.setTextSize(22);
        t.setTypeface(MEDIUM);
        t.setGravity(Gravity.CENTER);
        TextView u = new TextView(this);
        u.setText("Turn it on and put this phone on the same Wi-Fi. The app looks for it.");
        u.setTextColor(MUTED);
        u.setTextSize(15);
        u.setGravity(Gravity.CENTER);
        KeyView add = new KeyView(this, KeyView.NO_IR, false).label("Find my TV").color(ACCENT);
        add.textSize(16);
        add.onTap(new Runnable() { @Override public void run() { addTv(); } });
        b.addView(t);
        space(b, 8);
        b.addView(u, new LinearLayout.LayoutParams(px(280), -2));
        space(b, 20);
        b.addView(add, new LinearLayout.LayoutParams(px(200), px(54)));
        return b;
    }

    /** Adds a row of the keys this TV has; nothing when it has none of them. */
    private void keyRow(LinearLayout b, int height, int gapBelow, KeyView... keys) {
        ArrayList<View> have = new ArrayList<>();
        for (KeyView k : keys) if (k != null && (k.cmd() == KeyView.NO_IR || sender.can(k.cmd()))) have.add(k);
        if (have.isEmpty()) return;
        b.addView(row(px(8), have.toArray(new View[0])), new LinearLayout.LayoutParams(-1, px(height)));
        if (gapBelow > 0) space(b, gapBelow);
    }

    private View remoteBody(final Device d) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);

        appsRow = new FrameLayout(this);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, px(54));
        al.bottomMargin = px(10);
        b.addView(appsRow, al);

        final FrameLayout middle = new FrameLayout(this);
        final View pad = padCard(d), more = morePanel();
        middle.addView(pad, new FrameLayout.LayoutParams(-1, -1));
        if (more != null) {
            more.setVisibility(View.GONE);
            middle.addView(more, new FrameLayout.LayoutParams(-1, -1));
        }
        b.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1f));
        space(b, 10);

        keyRow(b, 50, 8, mediaKey(PREV, Icons.PREV, false), mediaKey(REWIND, Icons.REW, true),
                weighted(mediaKey(PLAY_PAUSE, Icons.PLAY_PAUSE, false).color(PLAY_BG).fg(PLAY_FG), 1.6f),
                mediaKey(FFWD, Icons.FFWD, true), mediaKey(NEXT, Icons.NEXT, false));

        KeyView volDn = new KeyView(this, VOL_DOWN, true).icon(Icons.VOL_DOWN).label("Vol \u2212").inline().color(VOL_BG).fg(VOL_FG);
        KeyView volUp = new KeyView(this, VOL_UP, true).icon(Icons.VOL_UP).label("Vol +").inline().color(VOL_BG).fg(VOL_FG);
        KeyView mute = new KeyView(this, MUTE, false).icon(Icons.MUTE).inline();
        volDn.textSize(13.5f);
        volUp.textSize(13.5f);
        mute.textSize(13f);
        muteKeys.add(mute);
        keyRow(b, 50, 10, weighted(volDn, 1.3f), weighted(mute, 0.9f), weighted(volUp, 1.3f));

        KeyView moreKey = null;
        if (more != null) {
            final KeyView k = new KeyView(this, KeyView.NO_IR, false).label("123").color(NAV_BG).fg(NAV_FG);
            k.textSize(14);
            k.setContentDescription("Numbers and more keys");
            weighted(k, 0.62f);
            final Runnable close = new Runnable() {
                @Override public void run() {
                    show(more, pad, true);
                    k.color(NAV_BG).fg(NAV_FG);
                    closeMore = null;
                }
            };
            k.onTap(new Runnable() {
                @Override public void run() {
                    if (closeMore != null) { closeMore.run(); return; }
                    show(pad, more, true);
                    k.color(ACCENT).fg(TEXT);
                    closeMore = close;
                }
            });
            moreKey = k;
        }
        keyRow(b, 58, 0, navKey(BACK, Icons.BACK, "Back"), navKey(HOME, Icons.HOME, "Home"), navKey(MENU, Icons.MENU, "Menu"), moreKey);
        return b;
    }

    /** Numbers, channels, input, captions, colours: whatever of these the TV has. Null when none. */
    private View morePanel() {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        for (int r = 0; r < 3; r++) keyRow(g, 52, 8, digit(r * 3 + 1), digit(r * 3 + 2), digit(r * 3 + 3));
        keyRow(g, 52, 8, extra("Exit", EXIT), digit(0), extra("Info", INFO));
        keyRow(g, 48, 8, extra("Ch \u2212", CH_DOWN), extra("Ch +", CH_UP), extra("Input", SOURCE), extra("Settings", SETTINGS));
        keyRow(g, 48, 8, extra("Captions", CAPTIONS), extra("Stop", STOP));
        keyRow(g, 40, 0, colour("Red", RED, 0xFFB3363B), colour("Green", GREEN, 0xFF2B7D4B),
                colour("Yellow", YELLOW, 0xFF8A6A14), colour("Blue", BLUE, 0xFF2F5CB8));
        if (g.getChildCount() == 0) return null;
        android.widget.ScrollView v = new android.widget.ScrollView(this);
        v.setFillViewport(true);
        g.setGravity(Gravity.CENTER_VERTICAL);
        v.addView(g, new FrameLayout.LayoutParams(-1, -2));
        return v;
    }

    private KeyView colour(String label, int cmd, int colour) {
        KeyView k = extra(label, cmd).color(colour);
        k.textSize(13);
        return k;
    }

    private KeyView mediaKey(int cmd, int icon, boolean repeats) {
        KeyView k = new KeyView(this, cmd, repeats).icon(icon).color(MEDIA_BG).fg(MEDIA_FG).iconSize(0.46f);
        k.setContentDescription(cmd == PREV ? "Previous" : cmd == NEXT ? "Next" : cmd == REWIND ? "Rewind"
                : cmd == FFWD ? "Fast forward" : "Play or pause");
        return k;
    }

    private KeyView navKey(int cmd, int icon, String label) {
        KeyView k = new KeyView(this, cmd, false).icon(icon).label(label).inline().color(NAV_BG).fg(NAV_FG);
        k.textSize(14);
        return k;
    }

    /** A view tagged with a row weight (see row()). */
    private <T extends View> T weighted(T v, float w) {
        v.setTag(w);
        return v;
    }

    /** Mute: outlined when sound is on; filled red with "Muted" when the device is muted. */
    private void refreshMute(Boolean muted) {
        boolean m = muted != null && muted;
        for (KeyView k : muteKeys) {
            if (m) {
                k.outline(false).color(MUTED_BG).fg(MUTED_FG).label("Muted");
            } else {
                k.outline(true).color(Color.TRANSPARENT).fg(VOL_FG).label(null);
                k.setContentDescription(muted == null ? "Mute" : "Mute, sound is on");
            }
        }
    }

    /** Touchpad card: speak/type + Pad|Air|Arrows + speed in its top bar; the chosen one fills the rest. */
    private View padCard(final Device d) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SURFACE);
        bg.setCornerRadius(px(22));
        bg.setStroke(px(1), LINE);
        card.setBackground(bg);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(px(8), px(8), px(8), 0);
        KeyView mic = new KeyView(this, KeyView.NO_IR, false).icon(Icons.MIC).color(TOOL_BG).fg(TOOL_FG).iconSize(0.5f);
        mic.setContentDescription("Speak to type on the device");
        mic.onTap(new Runnable() { @Override public void run() { voiceInput(); } });
        KeyView kb = new KeyView(this, KeyView.NO_IR, false).icon(Icons.KEYBOARD).color(TOOL_BG).fg(TOOL_FG).iconSize(0.5f);
        kb.setContentDescription("Type on the device");
        kb.onTap(new Runnable() { @Override public void run() { keyboardInput(); } });
        // Narrow phones (360 dp): leave a gap before Pad | Air | Arrows
        int tool = getResources().getConfiguration().screenWidthDp < 380 ? 41 : 46;
        boolean types = d.hasBt && BtHid.supported(this) || sender.canType();
        mic.setVisibility(types ? View.VISIBLE : View.GONE);
        kb.setVisibility(types ? View.VISIBLE : View.GONE);
        top.addView(mic, new LinearLayout.LayoutParams(px(tool), px(40)));
        LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(px(tool), px(40));
        kl.leftMargin = px(6);
        top.addView(kb, kl);
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        final FrameLayout content = new FrameLayout(this);
        final View touch = new MousePadView(this);
        final View arrows = new DPadView(this, 0.88f);
        content.addView(touch, new FrameLayout.LayoutParams(-1, -1));
        content.addView(arrows, new FrameLayout.LayoutParams(-1, -1));
        final boolean hasAir = AirPadView.available(this), hasPad = sender.canPoint();

        // Pad | Air | Arrows, remembered per device (0 pad, 1 arrows, 2 air)
        final String modeKey = "padmode_" + d.id;
        LinearLayout mode = new LinearLayout(this);
        mode.setPadding(px(3), px(3), px(3), px(3));
        GradientDrawable mb = new GradientDrawable();
        mb.setColor(BG);
        mb.setCornerRadius(px(11));
        mode.setBackground(mb);
        final TextView tTouch = modeSeg(hasAir ? "Pad" : "Touchpad"), tAir = modeSeg("Air"), tArrows = modeSeg("Arrows");
        tTouch.setContentDescription("Touchpad");
        tAir.setContentDescription("Air mouse");
        if (hasPad) mode.addView(tTouch, new LinearLayout.LayoutParams(-2, -1));
        if (hasAir) mode.addView(tAir, new LinearLayout.LayoutParams(-2, -1));
        mode.addView(tArrows, new LinearLayout.LayoutParams(-2, -1));
        final KeyView speed = new KeyView(this, KeyView.NO_IR, false).icon(Icons.GAUGE).inline().color(BG);
        speed.textSize(12.5f);
        final Runnable[] refresh = new Runnable[1];
        final View air = hasAir ? airPanel(d, new Runnable() { @Override public void run() { refresh[0].run(); } }) : null;
        if (hasAir) content.addView(air, new FrameLayout.LayoutParams(-1, -1));
        final Runnable apply = new Runnable() {
            @Override public void run() {
                int m = prefs().getInt(modeKey, sender.pointsFirst() ? 0 : 1);
                boolean ai = m == 2 && hasAir, ar = m == 1 || !ai && !hasPad;
                if (hasAir) air.setVisibility(ai ? View.VISIBLE : View.GONE);
                styleModeSeg(tAir, ai);
                touch.setVisibility(ar || ai ? View.GONE : View.VISIBLE);
                arrows.setVisibility(ar ? View.VISIBLE : View.GONE);
                styleModeSeg(tTouch, !ar && !ai);
                styleModeSeg(tArrows, ar);
                speed.setVisibility(ar || (ai && airFlick(d)) ? View.GONE : View.VISIBLE);
                speed.label(String.format(java.util.Locale.US, "%.1f×", prefs().getFloat(speedKey(d), 1f)));
                speed.setContentDescription("Pointer speed");
            }
        };
        refresh[0] = apply;
        tAir.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { prefs().edit().putInt(modeKey, 2).apply(); apply.run(); }
        });
        tTouch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { prefs().edit().putInt(modeKey, 0).apply(); apply.run(); }
        });
        tArrows.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { prefs().edit().putInt(modeKey, 1).apply(); apply.run(); }
        });
        speed.onTap(new Runnable() { @Override public void run() { speedPopup(speed, d, apply); } });
        top.addView(mode, new LinearLayout.LayoutParams(-2, px(36)));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(px(66), px(36));
        sl.leftMargin = px(6);
        top.addView(speed, sl);
        apply.run();

        card.addView(top, new LinearLayout.LayoutParams(-1, -2));
        card.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        return card;
    }

    /** The speed chip belongs to what is on screen: the touchpad and the air mouse keep separate speeds. */
    private String speedKey(Device d) {
        return prefs().getInt("padmode_" + d.id, 0) == 2 ? AirPadView.speedKey(d) : MousePadView.speedKey(d);
    }

    private boolean airFlick(Device d) { return !sender.canPoint() || prefs().getInt("airmode_" + d.id, 0) == 1; }

    /**
     * Air mouse: Pointer | Flick on top, the hold area with a scroll strip, and the buttons below.
     * TVs with no pointer get the flick area only.
     */
    private View airPanel(final Device d, final Runnable changed) {
        final AirPadView area = new AirPadView(this, d, airFlick(d));
        if (!sender.canPoint()) return area;
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setPadding(px(8), px(8), px(8), px(8));

        LinearLayout pick = new LinearLayout(this);
        pick.setPadding(px(3), px(3), px(3), px(3));
        GradientDrawable pb = new GradientDrawable();
        pb.setColor(BG);
        pb.setCornerRadius(px(13));
        pick.setBackground(pb);
        final TextView tPointer = modeSeg("Pointer"), tFlick = modeSeg("Flick");
        tPointer.setTextSize(13.5f);
        tFlick.setTextSize(13.5f);
        pick.addView(tPointer, new LinearLayout.LayoutParams(0, -1, 1f));
        pick.addView(tFlick, new LinearLayout.LayoutParams(0, -1, 1f));
        all.addView(pick, new LinearLayout.LayoutParams(-1, px(44)));
        space(all, 8);

        LinearLayout mid = new LinearLayout(this);
        mid.addView(area, new LinearLayout.LayoutParams(0, -1, 1f));
        final View strip = new AirPadView.Strip(this);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(px(46), -1);
        sl.leftMargin = px(8);
        mid.addView(strip, sl);
        all.addView(mid, new LinearLayout.LayoutParams(-1, 0, 1f));
        space(all, 8);

        // Click keeps the left button down while held, so a second thumb on the area drags.
        KeyView click = new KeyView(this, KeyView.NO_IR, false).label("Click");
        click.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_DOWN) mouse(0, 0, 0, 3);
                else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) mouse(0, 0, 0, 4);
                return false;
            }
        });
        KeyView rightClick = new KeyView(this, KeyView.NO_IR, false).label("Right click");
        rightClick.onTap(new Runnable() { @Override public void run() { mouse(0, 0, 0, 2); } });
        KeyView ok = new KeyView(this, OK, false).label("OK");
        for (KeyView k : new KeyView[]{click, rightClick, ok}) k.textSize(14);
        final View clicks = row(px(8), click, rightClick), okRow = row(px(8), ok);
        FrameLayout keys = new FrameLayout(this);
        keys.addView(clicks, new FrameLayout.LayoutParams(-1, -1));
        keys.addView(okRow, new FrameLayout.LayoutParams(-1, -1));
        all.addView(keys, new LinearLayout.LayoutParams(-1, px(50)));

        final Runnable show = new Runnable() {
            @Override public void run() {
                boolean f = airFlick(d);
                styleModeSeg(tPointer, !f);
                styleModeSeg(tFlick, f);
                area.setFlick(f);
                strip.setVisibility(f ? View.GONE : View.VISIBLE);
                clicks.setVisibility(f ? View.GONE : View.VISIBLE);
                okRow.setVisibility(f ? View.VISIBLE : View.GONE);
            }
        };
        View.OnClickListener choose = new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs().edit().putInt("airmode_" + d.id, v == tFlick ? 1 : 0).apply();
                show.run();
                changed.run();
            }
        };
        tPointer.setOnClickListener(choose);
        tFlick.setOnClickListener(choose);
        show.run();
        return all;
    }

    private TextView modeSeg(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12.5f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(10), 0, px(10), 0);
        return t;
    }

    private void styleModeSeg(TextView t, boolean on) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(px(8));
        d.setColor(on ? SURFACE_HI : Color.TRANSPARENT);
        t.setBackground(d);
        t.setTextColor(on ? TEXT : MUTED);
        t.setTypeface(on ? MEDIUM : Typeface.DEFAULT);
    }

    /** Pointer speed for this device: a slider in a small popup under the chip. Saved per device. */
    private void speedPopup(View anchor, final Device d, final Runnable after) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(14), px(12), px(14), px(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2A2F3A);
        bg.setCornerRadius(px(16));
        bg.setStroke(px(1), 0xFF3A404C);
        box.setBackground(bg);
        LinearLayout head = new LinearLayout(this);
        TextView name = new TextView(this);
        name.setText("Pointer speed  ·  " + d.title);
        name.setTextColor(MUTED);
        name.setTextSize(12.5f);
        final TextView val = new TextView(this);
        val.setTextColor(TEXT);
        val.setTextSize(12.5f);
        val.setTypeface(MEDIUM);
        head.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(val);
        box.addView(head);
        android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(27);   // 0.3 .. 3.0 (1.0 = one count per pixel)
        final String key = speedKey(d);
        float cur = prefs().getFloat(key, 1f);
        bar.setProgress(Math.round(cur * 10) - 3);
        val.setText(String.format(java.util.Locale.US, "%.1f×", cur));
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar sb, int p, boolean user) {
                float v = (p + 3) / 10f;
                val.setText(String.format(java.util.Locale.US, "%.1f×", v));
                if (user) {
                    prefs().edit().putFloat(key, v).apply();
                    after.run();
                }
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar sb) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {}
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, px(40));
        box.addView(bar, bl);
        LinearLayout ends = new LinearLayout(this);
        TextView slow = new TextView(this), fast = new TextView(this);
        slow.setText("Slow");
        fast.setText("Fast");
        slow.setTextColor(MUTED);
        fast.setTextColor(MUTED);
        slow.setTextSize(12);
        fast.setTextSize(12);
        ends.addView(slow, new LinearLayout.LayoutParams(0, -2, 1f));
        ends.addView(fast);
        box.addView(ends);
        android.widget.PopupWindow pw = new android.widget.PopupWindow(box, px(270), -2, true);
        pw.setElevation(px(12));
        pw.setOutsideTouchable(true);
        pw.showAsDropDown(anchor, -px(270) + anchor.getWidth(), px(6));
    }

    /** App icons (pinned apps) in one row; more than five scroll. Hold an icon to manage pins. */
    private void refreshPins() {
        FrameLayout box = appsRow;
        if (box == null) return;
        box.removeAllViews();
        java.util.List<View> tiles = new java.util.ArrayList<>();
        if (sender.canLaunch()) for (final TvAppStore.App a : TvAppStore.pins(this, dev)) {
            tiles.add(appTile(a.icon, a.label, a.label.substring(0, 1), a.pkg, new Runnable() {
                @Override public void run() { launchApp(a.label, a.command); }
            }));
        }
        box.setVisibility(tiles.isEmpty() ? View.GONE : View.VISIBLE);
        LinearLayout row = new LinearLayout(this);
        boolean scroll = tiles.size() > 5;
        for (int i = 0; i < tiles.size(); i++) {
            LinearLayout.LayoutParams lp = scroll ? new LinearLayout.LayoutParams(px(64), -1) : new LinearLayout.LayoutParams(0, -1, 1f);
            if (i > 0) lp.leftMargin = px(8);
            row.addView(tiles.get(i), lp);
        }
        if (scroll) {
            HorizontalScrollView sv = new HorizontalScrollView(this);
            sv.setHorizontalScrollBarEnabled(false);
            sv.addView(row, new FrameLayout.LayoutParams(-2, -1));
            box.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        } else {
            box.addView(row, new FrameLayout.LayoutParams(-1, -1));
        }
    }

    /** Hold menu on a pinned app: reorder, or open the full app list (pin and unpin live there). */
    private void pinMenu(View anchor, final String pkg, final String label) {
        java.util.List<TvAppStore.App> pins = TvAppStore.pins(this, dev);
        int at = -1;
        for (int i = 0; i < pins.size(); i++) if (pins.get(i).pkg.equals(pkg)) at = i;
        android.widget.PopupMenu m = new android.widget.PopupMenu(this, anchor);
        if (at > 0) m.getMenu().add(0, 1, 0, "Move left");
        if (at >= 0 && at < pins.size() - 1) m.getMenu().add(0, 2, 1, "Move right");
        m.getMenu().add(0, 4, 3, "All apps");
        m.setOnMenuItemClickListener(new android.widget.PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(android.view.MenuItem item) {
                switch (item.getItemId()) {
                    case 1: TvAppStore.movePin(MainActivity.this, dev, pkg, -1); break;
                    case 2: TvAppStore.movePin(MainActivity.this, dev, pkg, 1); break;
                    default: startActivity(new Intent(MainActivity.this, AppsActivity.class)); return true;
                }
                refreshPins();
                return true;
            }
        });
        m.show();
    }

    /** One app tile: the app's real icon, or its first letter. */
    private View appTile(Bitmap icon, final String label, String letter, final String pkg, final Runnable open) {
        FrameLayout t = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SURFACE);
        bg.setCornerRadius(px(15));
        t.setBackground(bg);
        t.setContentDescription(label);
        View inner;
        if (icon != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(icon);
            iv.setClipToOutline(true);
            inner = iv;
        } else {
            TextView tv = new TextView(this);
            tv.setText(letter.toUpperCase());
            tv.setTextColor(TEXT);
            tv.setTextSize(16);
            tv.setGravity(Gravity.CENTER);
            GradientDrawable lb = new GradientDrawable();
            lb.setCornerRadius(px(9));
            lb.setColor(SURFACE_HI);
            tv.setBackground(lb);
            inner = tv;
        }
        t.addView(inner, new FrameLayout.LayoutParams(px(32), px(32), Gravity.CENTER));
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                open.run();
            }
        });
        t.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                pinMenu(v, pkg, label);
                return true;
            }
        });
        return t;
    }

    private void show(final View out, final View in, boolean animate) {
        if (in.getVisibility() == View.VISIBLE && out.getVisibility() == View.GONE) return;
        out.animate().cancel();
        in.animate().cancel();
        if (!animate) {
            out.setVisibility(View.GONE);
            in.setAlpha(1f);
            in.setVisibility(View.VISIBLE);
            return;
        }
        out.animate().alpha(0f).setDuration(110).withEndAction(new Runnable() {
            @Override public void run() {
                out.setVisibility(View.GONE);
                in.setAlpha(0f);
                in.setVisibility(View.VISIBLE);
                in.animate().alpha(1f).setDuration(170).start();
            }
        }).start();
    }

    private KeyView extra(String label, int cmd) {
        KeyView k = new KeyView(this, cmd, false).label(label);
        k.textSize(14);
        return k;
    }

    private KeyView digit(int n) {
        KeyView k = new KeyView(this, DIGITS[n], false).label(String.valueOf(n));
        k.textSize(24);
        return k;
    }

    private LinearLayout row(int gap, View... keys) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < keys.length; i++) {
            float wgt = keys[i].getTag() instanceof Float ? (Float) keys[i].getTag() : 1f;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, wgt);
            if (i > 0) lp.leftMargin = gap;
            r.addView(keys[i], lp);
        }
        return r;
    }

    private void space(LinearLayout parent, int dpGap) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(-1, px(dpGap)));
    }

    int px(float dpVal) {
        return Math.round(dpVal * dp);
    }

    @Override
    protected void onPause() {
        super.onPause();
        release();
    }

    @Override
    protected void onStop() {
        super.onStop();
        ui.removeCallbacks(mutePoll);
        sender.releaseClient();   // with nothing visible, the link is let go for other clients
    }
}
