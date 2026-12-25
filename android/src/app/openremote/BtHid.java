package app.openremote;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppQosSettings;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import java.util.concurrent.Executor;

import static app.openremote.MainActivity.*;

/**
 * Bluetooth mode: the phone is a Bluetooth keyboard + mouse + media remote (HID device
 * profile, Android 9+). Works with any Android TV / box that is paired with the phone; needs
 * no Wi-Fi, no debugging, no IR line of sight. Only one app on the phone can be the Bluetooth
 * remote at a time.
 *
 * Call from the main thread. Reports go out on a "bt" thread in order.
 */
@SuppressLint("MissingPermission")   // every entry point checks hasPermission() first
final class BtHid {
    static final int OFF = 0, NO_PERMISSION = 1, BT_DISABLED = 2, UNSUPPORTED = 3, STARTING = 4,
            BUSY = 5, NO_HOST = 6, CONNECTING = 7, CONNECTED = 8, DISCONNECTED = 9;

    private static final byte KBD = 1, MOUSE = 2, CONSUMER = 3;

    // Written from the USB HID 1.11 specification (appendix B boot keyboard and mouse, plus a wheel)
    // and the HID usage tables (consumer page).
    private static final byte[] DESCRIPTOR = bytes(
            // Keyboard: modifiers (8 bits), reserved byte, six key slots
            0x05, 0x01,        // Usage Page (Generic Desktop)
            0x09, 0x06,        // Usage (Keyboard)
            0xA1, 0x01,        // Collection (Application)
            0x85, KBD,         //   Report ID
            0x05, 0x07,        //   Usage Page (Keyboard)
            0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x08, 0x81, 0x03,
            0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
            0xC0,
            // Mouse: three buttons, X, Y, wheel
            0x05, 0x01, 0x09, 0x02, 0xA1, 0x01,
            0x85, MOUSE,
            0x09, 0x01, 0xA1, 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x05, 0x81, 0x03,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
            0xC0, 0xC0,
            // Media and system keys: one 16-bit consumer usage
            0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01,
            0x85, CONSUMER,
            0x15, 0x00, 0x26, 0xFF, 0x03, 0x19, 0x00, 0x2A, 0xFF, 0x03, 0x75, 0x10, 0x95, 0x01, 0x81, 0x00,
            0xC0);

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    interface Listener { void onBtState(int state); }

    private final Context ctx;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Handler io;
    private final Executor ioExec;
    private BluetoothAdapter adapter;
    private BluetoothHidDevice hid;
    private boolean registered, wanted;
    private BluetoothDevice target, host;
    private int state = OFF;

    BtHid(Context c, Listener l) {
        ctx = c.getApplicationContext();
        listener = l;
        HandlerThread t = new HandlerThread("bt");
        t.start();
        io = new Handler(t.getLooper());
        ioExec = new Executor() {
            @Override public void execute(Runnable r) { io.post(r); }
        };
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
    }

    static boolean supported(Context c) {
        return Build.VERSION.SDK_INT >= 28 && c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH);
    }

    static boolean hasPermission(Context c) {
        return Build.VERSION.SDK_INT < 31
                || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    int state() { return state; }
    boolean connected() { return state == CONNECTED && host != null; }
    BluetoothDevice target() { return target; }

    String hostName() {
        BluetoothDevice d = host != null ? host : target;
        if (d == null) return null;
        try {
            String n = d.getName();
            return n != null ? n : d.getAddress();
        } catch (SecurityException e) {
            return d.getAddress();
        }
    }

    private void setState(final int s) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(new Runnable() { @Override public void run() { setState(s); } });
            return;
        }
        if (s == state) return;
        state = s;
        listener.onBtState(s);
    }

    /** Paired devices the user can pick as the TV. */
    BluetoothDevice[] bonded() {
        if (adapter == null || !hasPermission(ctx)) return new BluetoothDevice[0];
        try {
            return adapter.getBondedDevices().toArray(new BluetoothDevice[0]);
        } catch (SecurityException e) {
            return new BluetoothDevice[0];
        }
    }

    BluetoothDevice byAddress(String mac) {
        if (adapter == null || mac == null || !BluetoothAdapter.checkBluetoothAddress(mac)) return null;
        return adapter.getRemoteDevice(mac);
    }

    /** Sets the TV to connect to (null = none yet) and connects when registered. */
    void setTarget(BluetoothDevice d) {
        boolean changed = d == null ? target != null : !d.equals(target);
        target = d;
        if (!changed) return;
        if (host != null && hid != null && !host.equals(d)) {
            try { hid.disconnect(host); } catch (SecurityException ignored) { }
        }
        if (wanted) connect();
    }

    /** Registers as a Bluetooth remote (if needed) and connects to the target. */
    void start() {
        wanted = true;
        if (!supported(ctx) || adapter == null) { setState(UNSUPPORTED); return; }
        if (!hasPermission(ctx)) { setState(NO_PERMISSION); return; }
        if (!adapter.isEnabled()) { setState(BT_DISABLED); return; }
        if (hid == null) {
            setState(STARTING);
            adapter.getProfileProxy(ctx, proxyListener, BluetoothProfile.HID_DEVICE);
            return;
        }
        if (!registered) { register(); return; }
        connect();
    }

    /** Lets go of the TV and the HID registration (another app may then use it). */
    void stop() {
        wanted = false;
        if (hid != null) {
            try {
                if (host != null) hid.disconnect(host);
                if (registered) hid.unregisterApp();
            } catch (SecurityException ignored) { }
            if (adapter != null) adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid);
        }
        hid = null;
        registered = false;
        host = null;
        setState(OFF);
    }

    private final BluetoothProfile.ServiceListener proxyListener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            hid = (BluetoothHidDevice) proxy;
            if (wanted) register(); else stop();
        }
        @Override public void onServiceDisconnected(int profile) {
            hid = null;
            registered = false;
            host = null;
            setState(OFF);
        }
    };

    private void register() {
        if (hid == null) return;
        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                "Bluetooth Remote", "Android Remote", "Android", (byte) 0xC0, DESCRIPTOR);
        BluetoothHidDeviceAppQosSettings out = new BluetoothHidDeviceAppQosSettings(1, 800, 32, 2000, -1, -1);
        boolean ok;
        try {
            ok = hid.registerApp(sdp, null, out, ioExec, callback);
        } catch (SecurityException e) {
            ok = false;
        }
        if (!ok) setState(BUSY);   // another app is the phone's Bluetooth remote
    }

    private void connect() {
        if (hid == null || !registered) return;
        if (target == null) { setState(NO_HOST); return; }
        if (host != null && host.equals(target)) { setState(CONNECTED); return; }
        setState(CONNECTING);
        boolean ok;
        try {
            ok = hid.connect(target);
        } catch (SecurityException e) {
            ok = false;
        }
        if (!ok) setState(DISCONNECTED);
    }

    private final BluetoothHidDevice.Callback callback = new BluetoothHidDevice.Callback() {
        @Override public void onAppStatusChanged(BluetoothDevice plugged, final boolean reg) {
            ui.post(new Runnable() {
                @Override public void run() {
                    registered = reg;
                    if (!reg) {
                        host = null;
                        setState(wanted ? BUSY : OFF);
                        return;
                    }
                    if (wanted) connect(); else stop();
                }
            });
        }

        @Override public void onConnectionStateChanged(final BluetoothDevice d, final int s) {
            ui.post(new Runnable() {
                @Override public void run() {
                    if (s == BluetoothProfile.STATE_CONNECTED) {
                        host = d;
                        if (target == null) target = d;   // the TV connected to us: take it
                        setState(CONNECTED);
                    } else if (s == BluetoothProfile.STATE_CONNECTING) {
                        setState(CONNECTING);
                    } else if (s == BluetoothProfile.STATE_DISCONNECTED) {
                        if (d.equals(host)) host = null;
                        if (host == null) setState(registered ? DISCONNECTED : OFF);
                    }
                }
            });
        }

        @Override public void onGetReport(BluetoothDevice d, byte type, byte id, int bufferSize) {
            int n = id == KBD ? 8 : id == MOUSE ? 4 : id == CONSUMER ? 2 : 0;
            try {
                if (n > 0 && hid != null) hid.replyReport(d, type, id, new byte[n]);
                else if (hid != null) hid.reportError(d, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID);
            } catch (SecurityException ignored) { }
        }

        @Override public void onSetReport(BluetoothDevice d, byte type, byte id, byte[] data) {
            try { if (hid != null) hid.reportError(d, BluetoothHidDevice.ERROR_RSP_SUCCESS); }
            catch (SecurityException ignored) { }
        }
    };

    // ------------------------------------------------------------------ reports (io thread)

    private boolean report(byte id, byte[] data) {
        BluetoothHidDevice h = hid;
        BluetoothDevice d = host;
        if (h == null || d == null) return false;
        try {
            return h.sendReport(d, id, data);
        } catch (SecurityException e) {
            return false;
        }
    }

    private void kbd(int mod, int usage) {
        report(KBD, new byte[]{(byte) mod, 0, (byte) usage, 0, 0, 0, 0, 0});
    }

    private void consumer(int usage) {
        report(CONSUMER, new byte[]{(byte) (usage & 0xFF), (byte) (usage >> 8)});
    }

    /** Keyboard usage for a logical key (high bit 0x10000 = consumer usage instead), or -1. */
    static int usage(int key) {
        final int C = 0x10000;
        switch (key) {
            case UP: return 0x52;
            case DOWN: return 0x51;
            case LEFT: return 0x50;
            case RIGHT: return 0x4F;
            case OK: return 0x28;                 // Enter = select on Android TV
            case BACK: return C | 0x224;          // AC Back
            case HOME: return C | 0x223;          // AC Home
            case MENU: return 0x65;               // Application -> KEYCODE_MENU
            case SETTINGS: return C | 0x40;       // Menu
            case EXIT: return 0x29;               // Escape
            case VOL_UP: return C | 0xE9;
            case VOL_DOWN: return C | 0xEA;
            case MUTE: return C | 0xE2;
            case PLAY_PAUSE: return C | 0xCD;
            case NEXT: return C | 0xB5;
            case PREV: return C | 0xB6;
            case FFWD: return C | 0xB3;
            case REWIND: return C | 0xB4;
            case STOP: return C | 0xB7;
            case POWER: return C | 0x30;
            case CH_UP: return C | 0x9C;
            case CH_DOWN: return C | 0x9D;
            case INFO: return C | 0x60;
            default:
                if (key == DIGITS[0]) return 0x27;
                for (int n = 1; n < 10; n++) if (DIGITS[n] == key) return 0x1D + n;   // 1 = 0x1E
                return -1;
        }
    }

    /** One press of a logical key; false = no HID code for it or not connected. */
    boolean key(int key) { return hold(key, 0); }

    /** Holds a logical key for ms (0 = a tap). */
    boolean hold(int key, final long ms) {
        final int u = usage(key);
        if (u < 0 || !connected()) return false;
        io.post(new Runnable() {
            @Override public void run() {
                if ((u & 0x10000) != 0) consumer(u & 0xFFFF); else kbd(0, u);
                if (ms > 0) try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
                if ((u & 0x10000) != 0) consumer(0); else kbd(0, 0);
            }
        });
        return true;
    }

    /** Android key code as a keyboard press (Delete, Enter); false if not connected. */
    boolean androidKey(int keycode) {
        final int u = keycode == 67 ? 0x2A : keycode == 66 ? 0x28 : keycode == 112 ? 0x4C : -1;
        if (u < 0 || !connected()) return false;
        io.post(new Runnable() {
            @Override public void run() { kbd(0, u); kbd(0, 0); }
        });
        return true;
    }

    /** Types text on a US keyboard layout. Returns the number of characters it can't type. */
    int type(final String text) {
        if (!connected()) return -1;
        int skipped = 0;
        for (int i = 0; i < text.length(); i++) if (charKey(text.charAt(i)) < 0) skipped++;
        io.post(new Runnable() {
            @Override public void run() {
                for (int i = 0; i < text.length(); i++) {
                    int k = charKey(text.charAt(i));
                    if (k < 0) continue;
                    kbd(k >> 8, k & 0xFF);
                    kbd(0, 0);
                }
            }
        });
        return skipped;
    }

    private static final String SHIFTED = "!@#$%^&*()";
    private static final String PUNCT = "-=[]\\;'`,./";
    private static final String PUNCT_SHIFT = "_+{}|:\"~<>?";
    private static final int[] PUNCT_USAGE = {0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38};

    /** (modifier << 8) | usage for a character, or -1. Left shift = modifier 0x02. */
    static int charKey(char c) {
        if (c >= 'a' && c <= 'z') return 0x04 + (c - 'a');
        if (c >= 'A' && c <= 'Z') return 0x0200 | (0x04 + (c - 'A'));
        if (c >= '1' && c <= '9') return 0x1E + (c - '1');
        if (c == '0') return 0x27;
        if (c == ' ') return 0x2C;
        if (c == '\n') return 0x28;
        if (c == '\t') return 0x2B;
        int i = SHIFTED.indexOf(c);
        if (i >= 0) return 0x0200 | (i == 9 ? 0x27 : 0x1E + i);
        i = PUNCT.indexOf(c);
        if (i >= 0) return PUNCT_USAGE[i];
        i = PUNCT_SHIFT.indexOf(c);
        if (i >= 0) return 0x0200 | PUNCT_USAGE[i];
        return -1;
    }

    private final Object mouseLock = new Object();
    private int mdx, mdy, mWheel, mClick;
    private boolean mPosted;
    private byte held;   // mouse buttons held for a drag (io thread only)

    /** Pointer move / wheel / click (1 left, 2 right, 3-5 drag, see Sender.mergeClick); merged so nothing lags. */
    boolean mouse(int dx, int dy, int wheel, int click) {
        if (!connected()) return false;
        synchronized (mouseLock) {
            mdx += dx;
            mdy += dy;
            mWheel += wheel;
            if (click != 0) mClick = Sender.mergeClick(mClick, click);
            if (mPosted) return true;
            mPosted = true;
        }
        io.post(new Runnable() {
            @Override public void run() {
                int x, y, w, c;
                synchronized (mouseLock) {
                    x = mdx; y = mdy; w = mWheel; c = mClick;
                    mdx = mdy = mWheel = mClick = 0;
                    mPosted = false;
                }
                if (c == 3 || c == 5) {   // drag: left button held during the moves
                    held = 1;
                    report(MOUSE, new byte[]{held, 0, 0, 0});
                }
                while (x != 0 || y != 0 || w != 0) {
                    int sx = clamp(x), sy = clamp(y), sw = clamp(w);
                    report(MOUSE, new byte[]{held, (byte) sx, (byte) sy, (byte) sw});   // same sign as Linux REL_WHEEL
                    x -= sx; y -= sy; w -= sw;
                }
                if (c == 4 || c == 5) {
                    held = 0;
                    report(MOUSE, new byte[]{0, 0, 0, 0});
                } else if (c == 1 || c == 2) {
                    byte b = (byte) (c == 2 ? 2 : 1);
                    report(MOUSE, new byte[]{b, 0, 0, 0});
                    report(MOUSE, new byte[]{0, 0, 0, 0});
                }
            }
        });
        return true;
    }

    private static int clamp(int v) { return Math.max(-127, Math.min(127, v)); }
}
