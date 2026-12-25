package app.openremote;

import android.content.Context;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * adb path to one Android device. One adb connection, three long-lived streams:
 *  - keys:  `exec:cat > <key input node>`, raw input_event bytes (down, sync, up, sync)
 *  - mouse: `exec:cat > <pointer input node>`, raw REL/BTN events
 *  - sh:    `exec:sh` for slower commands (app launch, `input text`)
 * Writing raw bytes through `cat` costs one network round trip per write: no process
 * starts on the device. (`input keyevent` starts a Java VM per key, about a second.)
 * Not thread-safe: use from one worker thread.
 */
final class KeyLink {
    private static final int EV_SYN = 0, EV_KEY = 1, EV_REL = 2;

    private final Context ctx;
    private final String host, inputDev, mouseName;
    private Adb adb;
    private int[] keyStream, mouseStream, shStream;
    private String mouseDev;   // resolved on open: event numbers can change across boots
    private boolean wide;      // 64-bit userland: one input_event is 24 bytes, not 16

    KeyLink(Context ctx, String host, String inputDev, String mouseName) {
        this.ctx = ctx.getApplicationContext();
        this.host = host;
        this.inputDev = inputDev;
        this.mouseName = mouseName;
    }

    boolean isOpen() {
        return adb != null && adb.connected() && shStream != null;
    }

    void open() throws IOException {
        close();
        adb = new Adb(host, AdbKey.load(ctx));
        adb.connect();
        mouseDev = null;
        if (mouseName != null) {
            // Not /sys/class/input/*/device/*: SELinux denies sysfs to the shell user on some TVs.
            mouseDev = findMouse(adb.shell("cat /proc/bus/input/devices"), mouseName);
        }
        wide = (inputDev != null || mouseDev != null) && adb.shell("getprop ro.product.cpu.abi").contains("64");
        shStream = adb.open("exec:sh");
        if (inputDev != null) keyStream = adb.open("exec:cat > " + inputDev);
    }

    /** First input node whose name contains {@code name} and whose REL mask has X and Y (bits 0 and 1). */
    static String findMouse(String procDevices, String name) {
        String devName = null, handlers = null;
        for (String line : (procDevices + "\n\n").split("\n")) {
            line = line.trim();
            if (line.startsWith("N: Name=")) devName = line.substring(8);
            else if (line.startsWith("H: Handlers=")) handlers = line.substring(12);
            else if (line.startsWith("B: REL=") && devName != null && devName.contains(name)) {
                long rel;
                try {
                    String[] w = line.substring(7).trim().split("\\s+");
                    rel = Long.parseLong(w[w.length - 1], 16);   // lowest word holds bits 0-31
                } catch (NumberFormatException e) { continue; }
                if ((rel & 3) == 3 && handlers != null) {
                    for (String h : handlers.split("\\s+"))
                        if (h.matches("event\\d+")) return "/dev/input/" + h;
                }
            } else if (line.isEmpty()) { devName = null; handlers = null; }
        }
        return null;
    }

    private void ensureOpen() throws IOException {
        if (!isOpen()) open();
    }

    /** Presses and releases one Linux scancode on the device's IR input node. */
    void key(int scancode) throws IOException {
        ByteBuffer b = events(4);
        event(b, EV_KEY, scancode, 1);
        event(b, EV_SYN, 0, 0);
        event(b, EV_KEY, scancode, 0);
        event(b, EV_SYN, 0, 0);
        write(true, b.array());
    }

    /** Holds a scancode down for [ms] (a long press: Home -> Recents), then releases it. */
    void keyHold(int scancode, long ms) throws IOException {
        ByteBuffer b = events(2);
        event(b, EV_KEY, scancode, 1);
        event(b, EV_SYN, 0, 0);
        write(true, b.array());
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
        b = events(2);
        event(b, EV_KEY, scancode, 0);
        event(b, EV_SYN, 0, 0);
        write(true, b.array());
    }

    /**
     * Pointer: relative move, wheel steps, and an optional click (1 left, 2 right) or drag
     * button (3 left down before the move, 4 left up after it, 5 both; see Sender.mergeClick).
     */
    void mouse(int dx, int dy, int wheel, int click) throws IOException {
        ByteBuffer b = events(8);
        int n = 0;
        if (click == 3 || click == 5) {
            event(b, EV_KEY, 0x110, 1);   // BTN_LEFT held: the moves below drag
            event(b, EV_SYN, 0, 0);
            n += 2;
        }
        if (dx != 0) { event(b, EV_REL, 0, dx); n++; }
        if (dy != 0) { event(b, EV_REL, 1, dy); n++; }
        if (wheel != 0) { event(b, EV_REL, 8, wheel); n++; }
        if (dx != 0 || dy != 0 || wheel != 0) { event(b, EV_SYN, 0, 0); n++; }
        if (click == 4 || click == 5) {
            event(b, EV_KEY, 0x110, 0);
            event(b, EV_SYN, 0, 0);
            n += 2;
        } else if (click == 1 || click == 2) {
            int btn = click == 2 ? 0x111 : 0x110;   // BTN_RIGHT / BTN_LEFT
            event(b, EV_KEY, btn, 1);
            event(b, EV_SYN, 0, 0);
            event(b, EV_KEY, btn, 0);
            event(b, EV_SYN, 0, 0);
            n += 4;
        }
        if (n == 0) return;
        byte[] data = new byte[n * 16];
        System.arraycopy(b.array(), 0, data, 0, data.length);
        write(false, data);
    }

    /** Types text into the focused field (`input text`, about a second), then Enter if asked. */
    void text(String t, boolean enter) throws IOException {
        String arg = t.replace("%", "").replace(" ", "%s").replace("'", "'\\''");
        String cmd = arg.isEmpty() ? "" : "input text '" + arg + "'";
        if (enter) cmd += (cmd.isEmpty() ? "" : "; ") + "input keyevent 66";
        if (!cmd.isEmpty()) background("(" + cmd + ")");
    }

    /** Runs a shell line on the device in the background (no output, does not block keys). */
    void background(String command) throws IOException {
        ensureOpen();
        byte[] data = (command + " >/dev/null 2>&1 &\n").getBytes(StandardCharsets.UTF_8);
        try {
            ensureOpen();
            adb.send(shStream, data);
        } catch (IOException first) {
            open();
            adb.send(shStream, data);
        }
    }

    /** Runs a command and returns its raw output (e.g. `screencap -p`). */
    byte[] exec(String command) throws IOException {
        ensureOpen();
        try {
            ensureOpen();
            return adb.execBytes(command);
        } catch (IOException first) {
            open();
            return adb.execBytes(command);
        }
    }

    /**
     * Runs a command whose output is large (a screenshot) and returns it. adb output comes
     * in 4 KB packets on old adbd versions, each waiting for our ack: about 5 s for a
     * 2 MB frame over the phone's Wi-Fi. So the device sends it straight to a one-shot TCP
     * listener on the phone with busybox nc instead; plain adb is the fallback.
     */
    byte[] pull(String command) throws IOException {
        ensureOpen();
        java.net.InetAddress me = adb.localAddress();
        if (me != null) {
            try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, me)) {
                ss.setSoTimeout(8000);
                background(command + " | busybox nc " + me.getHostAddress() + " " + ss.getLocalPort());
                try (java.net.Socket s = ss.accept()) {
                    s.setSoTimeout(8000);
                    java.io.InputStream in = s.getInputStream();
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(1 << 21);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    if (out.size() > 0) return out.toByteArray();
                }
            } catch (java.net.SocketTimeoutException e) {
                // no busybox nc, or the phone isn't reachable from the device: use adb
            }
        }
        return exec(command);
    }

    /** Runs a shell command and returns its text output. */
    String shell(String command) throws IOException {
        return new String(exec(command), StandardCharsets.UTF_8);
    }

    /** Copies bytes to a file on the device (adb sync SEND). */
    void push(byte[] data, String path) throws IOException {
        ensureOpen();
        adb.push(data, path, 0644);
    }

    private void write(boolean keys, byte[] data) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                ensureOpen();
                int[] st;
                if (keys) {
                    st = keyStream;
                } else {
                    if (mouseDev == null) throw new NoMouse();
                    if (mouseStream == null) mouseStream = adb.open("exec:cat > " + mouseDev);
                    st = mouseStream;
                }
                adb.send(st, wide ? widen(data) : data);
                return;
            } catch (NoMouse e) {
                throw new IOException("No mouse input on this device");
            } catch (IOException e) {
                if (attempt > 0) throw e;
                open();                       // stale connection: reconnect once
            }
        }
    }

    // ------------------------------------------------------------------ live typing

    static final int TYPE_PORT = 5557;
    static final String HELPER_DEX = "/data/local/tmp/remote-tvapps.dex";
    private java.net.Socket typer;
    private java.io.OutputStream typerOut;

    /**
     * Sends one line to the TV's typing helper (tools/tvapps/TvType.java): "T<text>" types
     * characters, "K<keycode>" presses a key. Starts the helper the first time (push + run).
     */
    void typeLine(String line) throws IOException {
        byte[] data = (line + "\n").getBytes(StandardCharsets.UTF_8);
        for (int attempt = 0; ; attempt++) {
            try {
                ensureTyper();
                typerOut.write(data);
                typerOut.flush();
                return;
            } catch (IOException e) {
                closeTyper();
                if (attempt > 0) throw e;
            }
        }
    }

    /** Characters for the helper's T line (newline and backslash escaped). */
    static String typeEscape(String t) {
        return t.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "");
    }

    private void ensureTyper() throws IOException {
        if (typer != null && typer.isConnected() && !typer.isClosed()) return;
        if (connectTyper(500)) return;
        // Not running (first use, or it quit after 15 idle minutes): push the helper and start it.
        java.io.InputStream in = ctx.getAssets().open("tvapps.dex");
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        push(bo.toByteArray(), HELPER_DEX);
        background("CLASSPATH=" + HELPER_DEX + " nohup app_process /system/bin TvType " + TYPE_PORT + " </dev/null");
        long until = android.os.SystemClock.uptimeMillis() + 5000;
        while (android.os.SystemClock.uptimeMillis() < until) {
            try { Thread.sleep(250); } catch (InterruptedException ignored) { }
            if (connectTyper(400)) return;
        }
        throw new IOException("typing helper did not start");
    }

    private boolean connectTyper(int timeoutMs) {
        try {
            java.net.Socket s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress(host.replaceAll(":.*", ""), TYPE_PORT), timeoutMs);
            s.setTcpNoDelay(true);
            typer = s;
            typerOut = s.getOutputStream();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void closeTyper() {
        if (typer != null) try { typer.close(); } catch (IOException ignored) { }
        typer = null;
        typerOut = null;
    }

    void close() {
        closeTyper();
        if (adb != null) {
            for (int[] st : new int[][]{keyStream, mouseStream, shStream}) if (st != null) adb.closeStream(st);
            adb.close();
        }
        adb = null;
        keyStream = mouseStream = shStream = null;
    }

    private static final class NoMouse extends IOException {}

    /** 16-byte events to the 24-byte ones a 64-bit writer has to use (the time grows from 8 to 16 bytes). */
    static byte[] widen(byte[] e) {
        byte[] w = new byte[e.length / 16 * 24];
        for (int i = 0; i < e.length / 16; i++) System.arraycopy(e, i * 16 + 8, w, i * 24 + 16, 8);
        return w;
    }

    private static ByteBuffer events(int n) {
        return ByteBuffer.allocate(16 * n).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** struct input_event (32-bit): timeval 8 bytes (zero; the kernel stamps it), type, code, value. */
    private static void event(ByteBuffer b, int type, int code, int value) {
        b.putInt(0).putInt(0).putShort((short) type).putShort((short) code).putInt(value);
    }
}
