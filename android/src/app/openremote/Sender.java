package app.openremote;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The one sender for the whole app (main screen, TV screen view, floating remote). It owns the
 * choice of TV, the choice of connection and the single Wi-Fi link: many TVs take one network
 * client at a time, so the app never opens two.
 * The link is let go once nothing of the app is visible (see {@link #acquire}) and after a
 * minute without use, so another phone can connect.
 * Call from the main thread; callbacks arrive on the main thread.
 */
final class Sender {
    interface Listener {
        void onState(int wifiState);
        void onHint(String msg);
        /** A press just went out over this connection (LINK_IR, LINK_WIFI or LINK_BT). */
        void onSent(int route);
        void onDevice(Device d);
        /** Mute state changed: true, false, or null when unknown. */
        default void onMute(Boolean muted) {}
    }

    static final int LINK_IR = 0, LINK_WIFI = 1, LINK_BT = 2, LINK_AUTO = 3;
    static final int STATE_UNKNOWN = 0, STATE_CONNECTING = 1, STATE_OK = 2, STATE_FAILED = 3;

    static final String PREFS = "MainActivity";   // the file Activity.getPreferences() used
    static final String PREF_LINK = "link", PREF_HOST = "host", PREF_DEVICE = "device";

    private static final long IDLE_CLOSE_MS = 60000, RETRY_MS = 3000, RELEASE_GRACE_MS = 1500;
    /** While Wi-Fi is down and the app is on screen: look for it again this often, so it takes over by itself. */
    private static final long WIFI_LOOK_MS = 6000;
    /** Wi-Fi is back: Bluetooth is let go after this long (not at once, in case Wi-Fi drops again). */
    private static final long BT_DROP_MS = 10000;
    /**
     * Bluetooth stays connected this long after the app leaves the screen (screen off, another app),
     * through {@link BtKeepService}; then the TV is let go to save battery.
     */
    private static final long BT_RELEASE_MS = 10 * 60 * 1000;

    interface IoTask { void run() throws IOException; }
    interface IoCall<T> { T call(Wire link) throws IOException; }
    interface Result<T> { void done(T value, IOException error); }

    private static Sender instance;

    static Sender get(Context c) {
        if (instance == null) instance = new Sender(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Handler irHandler, adbHandler;
    private final boolean hasIr;
    private final List<Listener> listeners = new ArrayList<>();
    private final AtomicBoolean wifiBusy = new AtomicBoolean(false);

    private Device dev;
    private int link;
    private Wire keyLink;   // null = this TV has no Wi-Fi part
    private boolean needsPairing;
    private int wifiState = STATE_UNKNOWN;
    private long lastWarmUp;
    private int visible;
    private Boolean muted;   // null = unknown
    private final BtHid bt;

    private final Runnable stopBt = new Runnable() {
        @Override public void run() {
            if (visible > 0) return;
            bt.stop();
            BtKeepService.stop(ctx);
        }
    };

    private final Runnable closeLink = new Runnable() {
        @Override public void run() {
            final Wire kl = keyLink;
            if (kl == null) return;
            adbHandler.post(new Runnable() {
                @Override public void run() { kl.close(); }
            });
        }
    };

    private final Runnable wifiLook = new Runnable() {
        @Override public void run() {
            if (visible > 0 && wifiWanted() && wifiState == STATE_FAILED) warmUp();
        }
    };

    private final Runnable dropBt = new Runnable() {
        @Override public void run() {
            if (link != LINK_AUTO || btWanted()) return;
            bt.stop();
            BtKeepService.stop(ctx);
        }
    };

    private Sender(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        hasIr = Ir.available(c);
        HandlerThread t = new HandlerThread("ir");
        t.start();
        irHandler = new Handler(t.getLooper());
        HandlerThread a = new HandlerThread("wifi");
        a.start();
        adbHandler = new Handler(a.getLooper());
        dev = Tvs.byId(c, prefs.getString(PREF_DEVICE, ""));
        link = prefs.getInt(linkPref(dev), LINK_AUTO);
        keyLink = newKeyLink(dev);
        bt = new BtHid(c, new BtHid.Listener() {
            @Override public void onBtState(int s) {
                if (s == BtHid.CONNECTED && bt.target() != null) {
                    prefs.edit().putString(btPref(dev), bt.target().getAddress()).apply();
                }
                for (Listener l : new ArrayList<>(listeners)) l.onState(wifiState);
            }
        });
        if (link == LINK_BT && !BtHid.supported(c)) link = LINK_AUTO;
    }

    // ------------------------------------------------------------------ state

    Device device() { return dev; }
    /** LINK_AUTO, or the connection the user pinned. */
    int link() { return link; }
    /** The connection that carries the next press right now, or LinkPolicy.NONE. */
    int route() { return LinkPolicy.route(link, dev.hasWifi(), wifiState, bt.connected(), hasIr()); }
    int wifiState() { return wifiState; }
    /** This phone can send IR and the TV file has codes for it. */
    boolean hasIr() { return hasIr && dev.ir != null; }
    boolean wifiOn() { return dev.hasWifi() && (link == LINK_WIFI || route() == LINK_WIFI); }
    boolean btOn() { return link == LINK_BT || route() == LINK_BT; }
    /** Wi-Fi should be connected whenever it can be. */
    private boolean wifiWanted() { return dev.hasWifi() && (link == LINK_WIFI || link == LINK_AUTO); }
    /**
     * Bluetooth should be connected: pinned, or automatic with Wi-Fi down. It is not held ready
     * while Wi-Fi works, so the battery is spared and another phone can be the TV's remote.
     */
    private boolean btWanted() {
        if (link == LINK_BT) return true;
        return link == LINK_AUTO && dev.hasBt && (!dev.hasWifi() || wifiState == STATE_FAILED)
                && btHost(dev) != null && BtHid.supported(ctx) && BtHid.hasPermission(ctx);
    }
    BtHid bt() { return bt; }

    private static String btPref(Device d) { return "bt_host_" + d.id; }

    /** The Bluetooth TV saved for this device (address), or null. */
    String btHost(Device d) { return prefs.getString(btPref(d), null); }

    void setBtHost(Device d, String mac) {
        prefs.edit().putString(btPref(d), mac).apply();
        if (d == dev) bt.setTarget(bt.byAddress(mac));
    }

    /** (Re)starts Bluetooth mode: after a permission grant or Bluetooth being switched on. */
    void startBt() {
        if (!btWanted()) return;
        bt.setTarget(bt.byAddress(btHost(dev)));
        bt.start();
        BtKeepService.start(ctx);   // Android drops a background HID app without one
    }
    SharedPreferences prefs() { return prefs; }

    String host(Device d) {
        return d.hasWifi() ? prefs.getString(hostPref(d), d.fileHost()) : "";
    }

    private static String linkPref(Device d) { return "linkmode_" + d.id; }
    private static String hostPref(Device d) { return PREF_HOST + "_" + d.id; }

    private Wire newKeyLink(Device d) { return d.hasWifi() ? Wires.make(ctx, d, host(d)) : null; }

    /** The TV answered, but this phone has to be paired first. */
    boolean needsPairing() { return needsPairing; }

    /** Pairing was done (or the TV's file changed): connect again. */
    void reload() { setDevice(Tvs.byId(ctx, dev.id)); }

    private boolean btCan() { return dev.hasBt && BtHid.supported(ctx); }

    /** Whether any connection of this TV and this phone can carry the key. */
    boolean can(int cmd) {
        return hasIr && dev.ir(cmd) != null || btCan() && BtHid.usage(cmd) >= 0
                || keyLink != null && Keys.name(cmd) != null && keyLink.has(Keys.name(cmd));
    }

    /** Whether a pointer can be moved on this TV, over Wi-Fi or Bluetooth. */
    boolean canPoint() { return btCan() || keyLink != null && keyLink.hasPointer(); }
    boolean listsApps() { return keyLink != null && keyLink.listsApps(); }
    /** Whether the pointer works on the connection used first; if not, the arrows are the better start. */
    boolean pointsFirst() { return keyLink == null ? btCan() : keyLink.hasPointer(); }
    boolean canLaunch() { return keyLink != null && keyLink.canLaunch(); }
    /** Whether the TV's screen can be shown on the phone. */
    boolean canShowScreen() { return keyLink instanceof AdbWire; }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    /** A screen or the floating remote became visible: keep the link. */
    void acquire() {
        visible++;
        ui.removeCallbacks(closeLink);
        ui.removeCallbacks(stopBt);
        if (wifiWanted()) warmUp();
        if (btWanted()) startBt();
    }

    /** It went away; with nothing visible left the link is closed shortly after. */
    void releaseClient() {
        visible = Math.max(0, visible - 1);
        if (visible == 0) {
            ui.removeCallbacks(closeLink);
            ui.postDelayed(closeLink, RELEASE_GRACE_MS);
            ui.removeCallbacks(stopBt);
            ui.postDelayed(stopBt, BT_RELEASE_MS);
        }
    }

    Boolean muted() { return muted; }

    private void setMuted(Boolean m) {
        if (m == muted || (m != null && m.equals(muted))) return;
        muted = m;
        for (Listener l : new ArrayList<>(listeners)) l.onMute(m);
    }

    /**
     * Reads the device's real mute state over the network, in every mode (Bluetooth and IR keys
     * still go their own way; only this read uses Wi-Fi), so a mute from another remote or phone
     * shows too. When it can't be read the state is unknown (null) and the Mute key is a plain
     * key: the app never guesses it from its own presses.
     */
    void refreshMute() {
        if (!dev.hasWifi() || (wifiWanted() && wifiState == STATE_FAILED)) {
            setMuted(null);
            return;
        }
        final Device d = dev;
        call(new IoCall<Boolean>() {
            @Override public Boolean call(Wire link) throws IOException {
                return link.muted();
            }
        }, new Result<Boolean>() {
            @Override public void done(Boolean value, IOException error) {
                if (d != dev) return;
                setMuted(error == null ? value : null);
                // This read runs every few seconds, so it also notices Wi-Fi going away.
                if (error != null && wifiWanted() && wifiState == STATE_OK) warmUp();
            }
        });
    }

    /** Long press of Power: the device's own power menu (Android boxes: power off, restart). */
    void powerMenu() {
        sendHold(MainActivity.POWER, 1500);
    }

    /** One press, like the TV's own remote. Bluetooth or IR takes over when a sleeping TV has left Wi-Fi. */
    void power() {
        send(MainActivity.POWER, false);
    }

    void setDevice(Device d) {
        dev = d;
        needsPairing = false;
        setMuted(null);
        prefs.edit().putString(PREF_DEVICE, d.id).apply();
        link = prefs.getInt(linkPref(d), LINK_AUTO);
        if (link == LINK_BT && !BtHid.supported(ctx)) link = LINK_AUTO;
        newLink();
        if (btWanted()) startBt(); else { bt.stop(); BtKeepService.stop(ctx); }
        for (Listener l : new ArrayList<>(listeners)) l.onDevice(d);
    }

    /** LINK_AUTO, or pin one connection. Remembered per device. */
    void setLink(int l) {
        if (l == link) return;
        link = l;
        prefs.edit().putInt(linkPref(dev), link).apply();
        ui.removeCallbacks(dropBt);
        ui.removeCallbacks(wifiLook);
        setState(STATE_UNKNOWN);
        if (btWanted()) {
            startBt();
        } else {
            bt.stop();   // let go of the TV so another remote can use it
            BtKeepService.stop(ctx);
        }
        if (wifiWanted()) warmUp();
        hint(l == LINK_AUTO ? "Automatic: Wi-Fi, then Bluetooth, then IR"
                : "Staying on " + (l == LINK_WIFI ? "Wi-Fi" : l == LINK_BT ? "Bluetooth" : "IR") + ". Tap it again for automatic");
    }

    void btNotReady() {
        int s = bt.state();
        if (s == BtHid.BUSY) hint("Another app is the phone's Bluetooth remote (close the other remote app)");
        else if (s == BtHid.NO_HOST) hint("Pick the TV: hold the Bluetooth name");
        else if (s == BtHid.BT_DISABLED) hint("Turn Bluetooth on");
        else if (s == BtHid.NO_PERMISSION) hint("Allow Nearby devices for Remote");
        else if (s == BtHid.UNSUPPORTED) hint("This phone can't be a Bluetooth remote");
        else hint("Bluetooth not connected" + (bt.hostName() != null ? " to " + bt.hostName() : ""));
        if (s == BtHid.DISCONNECTED || s == BtHid.OFF) startBt();
    }

    void setHost(Device d, String host) {
        prefs.edit().putString(hostPref(d), host).apply();
        if (d == dev) newLink();
    }

    private void newLink() {
        final Wire old = keyLink;
        if (old != null) adbHandler.post(new Runnable() {
            @Override public void run() { old.close(); }
        });
        keyLink = newKeyLink(dev);
        setState(STATE_UNKNOWN);
        if (wifiWanted()) warmUp();
    }

    /** Wi-Fi did not answer: automatic moves on to Bluetooth (IR carries presses until it is up). */
    private void wifiFailed() {
        boolean fresh = wifiState != STATE_FAILED;
        setState(STATE_FAILED);
        ui.removeCallbacks(dropBt);
        ui.removeCallbacks(wifiLook);
        if (visible > 0 && wifiWanted()) ui.postDelayed(wifiLook, WIFI_LOOK_MS);
        if (fresh && visible > 0 && btWanted()) startBt();
    }

    private void wifiWorks() {
        if (wifiState == STATE_OK) return;
        needsPairing = false;
        setState(STATE_OK);
        ui.removeCallbacks(wifiLook);
        if (link == LINK_AUTO && bt.state() != BtHid.OFF) {
            ui.removeCallbacks(dropBt);
            ui.postDelayed(dropBt, BT_DROP_MS);
        }
    }

    private void setState(int s) {
        wifiState = s;
        for (Listener l : new ArrayList<>(listeners)) l.onState(s);
    }

    private void hint(String msg) {
        for (Listener l : new ArrayList<>(listeners)) l.onHint(msg);
    }

    private void sent(int route) {
        for (Listener l : new ArrayList<>(listeners)) l.onSent(route);
    }

    /** A press found its connection down: try to get the better ones back, without making it wait. */
    private void reconnect(int cmd) {
        if (wifiWanted() && wifiState == STATE_FAILED && SystemClock.uptimeMillis() - lastWarmUp > RETRY_MS) warmUp();
        int s = bt.state();
        if (btWanted() && !bt.connected() && BtHid.usage(cmd) >= 0 && s != BtHid.CONNECTING && s != BtHid.STARTING) startBt();
    }

    private void touch() {
        ui.removeCallbacks(closeLink);
        ui.postDelayed(closeLink, IDLE_CLOSE_MS);
    }

    // ------------------------------------------------------------------ keys

    /**
     * Sends a key over the best connection ({@link LinkPolicy}). A key that connection has no code
     * for goes over the next one that has; a key with no IR code still goes over Wi-Fi.
     */
    void send(int cmd, boolean isRepeat) {
        if (dispatch(cmd, isRepeat, 0) && isVolumeKey(cmd)) refreshMuteSoon();   // read back, never guessed
    }

    /** @param holdMs 0 = a tap, else how long to hold the key down */
    private boolean dispatch(int cmd, boolean isRepeat, final long holdMs) {
        int[] ir = holdMs > 0 ? dev.irHold(cmd) : null;
        if (ir == null) ir = dev.ir(cmd);
        final String name = Keys.name(cmd);
        final Wire w = keyLink;
        IoTask wifi = null;
        if (w != null && name != null && w.has(name)) {
            wifi = new IoTask() {
                @Override public void run() throws IOException { w.key(name, holdMs); }
            };
        }
        int route = route();
        if (!isRepeat) reconnect(cmd);
        if (route == LINK_WIFI && wifi != null) {
            sendWifi(wifi, isRepeat, ir, cmd, holdMs);
            return true;
        }
        if (route != LINK_IR && bt.connected() && bt.hold(cmd, holdMs)) {
            sent(LINK_BT);
            return true;
        }
        if (ir != null && hasIr) {
            sendIr(ir);
            return true;
        }
        if (link == LINK_BT && BtHid.usage(cmd) >= 0) {
            if (!isRepeat) btNotReady();
            return false;
        }
        if (wifi != null && (ir == null || link != LINK_IR)) {
            sendWifi(wifi, isRepeat, null, cmd, holdMs);
            return true;
        }
        hint(ir != null ? "This phone has no IR blaster" : "No code for this key on the " + dev.title);
        return false;
    }

    private static boolean isVolumeKey(int cmd) {
        return cmd == MainActivity.MUTE || cmd == MainActivity.VOL_UP || cmd == MainActivity.VOL_DOWN;
    }

    private final Runnable muteSoon = new Runnable() { @Override public void run() { refreshMute(); } };

    private void refreshMuteSoon() {
        ui.removeCallbacks(muteSoon);
        ui.postDelayed(muteSoon, 700);
    }

    /** Long press of a key (held about a second). */
    void sendHold(int cmd) { sendHold(cmd, 900); }

    void sendHold(int cmd, final long ms) { dispatch(cmd, false, ms); }

    private void sendIr(final int[] pattern) {
        if (!hasIr) {
            hint("This phone has no IR blaster");
            return;
        }
        sent(LINK_IR);
        final int carrier = dev.carrierHz;
        irHandler.post(new Runnable() {
            @Override public void run() {
                if (!Ir.transmit(ctx, carrier, pattern)) {
                    ui.post(new Runnable() {
                        @Override public void run() { hint("IR send failed"); }
                    });
                }
            }
        });
    }

    /**
     * Runs a Wi-Fi task on the adb thread. Repeats are dropped while the previous key is
     * still being written.
     * @param irFallback IR frame to send instead if Wi-Fi fails, or null for none
     */
    void sendWifi(IoTask task, boolean isRepeat, int[] irFallback) {
        sendWifi(task, isRepeat, irFallback, -1, 0);
    }

    /** @param cmd the key, so that automatic mode can try Bluetooth before IR; -1 = not a key */
    private void sendWifi(final IoTask task, boolean isRepeat, final int[] irFallback, final int cmd, final long holdMs) {
        if (!wifiBusy.compareAndSet(false, true)) {
            if (isRepeat) return;
            // a fresh press while busy: queue it behind the running one
        }
        if (wifiState == STATE_UNKNOWN) setState(STATE_CONNECTING);
        sent(LINK_WIFI);
        touch();
        final Wire kl = keyLink;
        final Device d = dev;
        adbHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    task.run();
                    ui.post(new Runnable() {
                        @Override public void run() { if (kl == keyLink) wifiWorks(); }
                    });
                } catch (final IOException e) {
                    kl.close();
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (kl != keyLink) return;
                            wifiFailed();
                            if (cmd >= 0 && link == LINK_AUTO && bt.hold(cmd, holdMs)) {
                                sent(LINK_BT);
                            } else if (irFallback != null && hasIr) {
                                sendIr(irFallback);   // the IR dot and the line beside it say so
                            } else {
                                hint(d.title + " not reachable on Wi-Fi" + (e.getMessage() != null ? ": " + e.getMessage() : ""));
                            }
                        }
                    });
                } finally {
                    wifiBusy.set(false);
                }
            }
        });
    }

    /** Opens the connection and streams ahead of the first press. */
    void warmUp() {
        if (keyLink == null) return;
        lastWarmUp = SystemClock.uptimeMillis();
        if (wifiState == STATE_UNKNOWN) setState(STATE_CONNECTING);
        touch();
        final Wire kl = keyLink;
        adbHandler.post(new Runnable() {
            @Override public void run() {
                String err = null;
                boolean pair = false;
                try {
                    if (!kl.isOpen()) kl.open();
                } catch (IOException e) {
                    kl.close();
                    err = e.getMessage() == null ? "" : e.getMessage();
                    pair = e instanceof Wire.NeedsPairing;
                }
                final String error = err;
                final boolean pairing = pair;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (kl != keyLink) return;
                        needsPairing = pairing;
                        if (wifiWanted()) { if (error == null) wifiWorks(); else wifiFailed(); }
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ pointer, typing, apps

    private final Object mouseLock = new Object();
    private int mdx, mdy, mWheel, mClick;
    private boolean mPosted;

    /**
     * Click codes: 1 left click, 2 right click, 3 left button down (drag starts), 4 left button
     * up (drag ends), 5 = down + the queued moves + up (both landed in one batch).
     */
    static int mergeClick(int pending, int click) {
        return pending == 3 && click == 4 ? 5 : click;
    }

    /** Queues pointer motion; moves are merged so a slow link never lags behind the finger. */
    void mouse(int dx, int dy, int wheel, int click) {
        if (btOn()) {
            if (!bt.mouse(dx, dy, wheel, click)) { if (click != 0) btNotReady(); }
            else if (click != 0 && click != 4) sent(LINK_BT);
            return;
        }
        if (keyLink == null || !keyLink.hasPointer()) {
            hint(btCan() ? "On this TV the pointer needs Bluetooth: tap BT above" : "This TV has no pointer");
            return;
        }
        if (wifiWanted() && wifiState == STATE_FAILED) {
            reconnect(MainActivity.OK);
            hint("The pointer needs Wi-Fi or Bluetooth");
            return;
        }
        if (click != 0 && click != 4) sent(LINK_WIFI);
        synchronized (mouseLock) {
            mdx += dx;
            mdy += dy;
            mWheel += wheel;
            if (click != 0) mClick = mergeClick(mClick, click);
            if (mPosted) return;
            mPosted = true;
        }
        touch();
        final Wire kl = keyLink;
        final Device d = dev;
        adbHandler.post(new Runnable() {
            @Override public void run() {
                int x, y, w, c;
                synchronized (mouseLock) {
                    x = mdx; y = mdy; w = mWheel; c = mClick;
                    mdx = mdy = mWheel = mClick = 0;
                    mPosted = false;
                }
                try {
                    kl.mouse(x, y, w, c);
                    ui.post(new Runnable() {
                        @Override public void run() { if (kl == keyLink && wifiWanted()) wifiWorks(); }
                    });
                } catch (final IOException e) {
                    kl.close();
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (kl == keyLink && wifiWanted()) wifiFailed();
                            hint(d.title + ": " + (e.getMessage() != null ? e.getMessage() : "not reachable on Wi-Fi"));
                        }
                    });
                }
            }
        });
    }

    /** True when typing can reach the device (over Bluetooth, or Wi-Fi when the TV takes text). */
    boolean canType() { return btOn() || keyLink != null && keyLink.canType(); }

    /** Types characters into the focused field: Bluetooth keyboard, or the TV's typing helper. */
    void typeChars(final String t) {
        if (t.isEmpty()) return;
        if (btOn()) {
            int skipped = bt.type(t);
            if (skipped < 0) btNotReady();
            else if (skipped > 0) hint("Only English letters and symbols can be typed (" + skipped + " skipped)");
            return;
        }
        final Wire w = keyLink;
        if (w == null || !w.canType()) return;
        sendWifi(new IoTask() {
            @Override public void run() throws IOException { w.type(t); }
        }, false, null);
    }

    /** One Android key in the focused field: 67 Delete, 66 Enter. */
    void typeKey(final int keycode) {
        if (btOn()) {
            if (!bt.androidKey(keycode)) btNotReady();
            return;
        }
        final Wire w = keyLink;
        if (w == null || !w.canType()) return;
        sendWifi(new IoTask() {
            @Override public void run() throws IOException { if (keycode == 67) w.delete(); else w.enter(); }
        }, false, null);
    }

    void typeText(String t, boolean enter) {
        typeChars(t);
        if (enter) typeKey(66);
    }

    /** Opens an app; what `open` means depends on the driver (spec/tv-file.md). */
    void launch(final String open) {
        final Wire w = keyLink;
        if (w == null) return;
        sendWifi(new IoTask() {
            @Override public void run() throws IOException { w.launch(open); }
        }, false, null);
    }

    /** Runs a shell command on an adb device in the background (taps on the screen view). */
    void run(final String command) {
        if (!canShowScreen()) return;
        final KeyLink l = ((AdbWire) keyLink).link;
        sendWifi(new IoTask() {
            @Override public void run() throws IOException { l.background(command); }
        }, false, null);
    }

    /** Runs work that needs the link and returns a value (app list, screenshot). */
    <T> void call(final IoCall<T> work, final Result<T> result) {
        if (keyLink == null) {
            result.done(null, new IOException("The " + dev.title + " has no Wi-Fi link"));
            return;
        }
        touch();
        final Wire kl = keyLink;
        adbHandler.post(new Runnable() {
            @Override public void run() {
                T value = null;
                IOException error = null;
                try {
                    value = work.call(kl);
                } catch (IOException e) {
                    kl.close();
                    error = e;
                } catch (RuntimeException e) {
                    error = new IOException(e.toString());
                }
                final T v = value;
                final IOException err = error;
                ui.post(new Runnable() {
                    @Override public void run() { result.done(v, err); }
                });
            }
        });
    }
}
