import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Live typing helper. Runs on the TV through app_process as the shell user (which may inject
 * input), so each letter lands at once instead of costing a new `input text` process (~1 s).
 *
 *   CLASSPATH=/data/local/tmp/remote-tvapps.dex app_process /system/bin TvType [port]
 *
 * TCP port 5557 by default, LAN and loopback clients only. Line protocol, UTF-8:
 *   T<text>     type these characters into the focused field
 *   K<keycode>  press one Android key code (67 = Delete, 66 = Enter)
 *   P           ping, answered with "ok <version>"
 * A second copy exits at once (port taken). Exits after 15 minutes without a client.
 */
public final class TvType {
    static final String VERSION = "1";
    private static final long IDLE_EXIT_MS = 15 * 60 * 1000;

    private static Object im;
    private static Method inject;
    private static final KeyCharacterMap KCM = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 5557;
        Class<?> imc = Class.forName("android.hardware.input.InputManager");
        im = imc.getMethod("getInstance").invoke(null);
        inject = imc.getMethod("injectInputEvent", InputEvent.class, int.class);

        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress(port));
        } catch (java.io.IOException e) {
            System.out.println("already running");
            return;   // another copy has the port
        }
        ss.setSoTimeout((int) IDLE_EXIT_MS);
        System.out.println("listening " + port);
        while (true) {
            final Socket s;
            try {
                s = ss.accept();
            } catch (SocketTimeoutException idle) {
                System.exit(0);
                return;
            }
            InetAddress a = s.getInetAddress();
            if (!(a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress())) {
                s.close();
                continue;
            }
            Thread t = new Thread(new Runnable() {
                @Override public void run() { serve(s); }
            });
            t.setDaemon(true);
            t.start();
        }
    }

    private static void serve(Socket s) {
        try {
            s.setTcpNoDelay(true);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            java.io.OutputStream out = s.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty()) continue;
                char c = line.charAt(0);
                String arg = line.substring(1);
                synchronized (TvType.class) {
                    if (c == 'T') {
                        type(arg.replace("\\n", "\n").replace("\\\\", "\\"));
                    } else if (c == 'K') {
                        try { press(Integer.parseInt(arg.trim())); } catch (NumberFormatException ignored) { }
                    } else if (c == 'P') {
                        out.write(("ok " + VERSION + "\n").getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                }
            }
        } catch (Exception ignored) {
            // client went away
        } finally {
            try { s.close(); } catch (java.io.IOException ignored) { }
        }
    }

    private static void type(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            KeyEvent[] evs = KCM.getEvents(new char[]{ch});
            if (evs == null) continue;   // no key for it on a US keyboard (same as `input text`)
            for (KeyEvent e : evs) send(e);
        }
    }

    private static void press(int keycode) {
        long now = SystemClock.uptimeMillis();
        send(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keycode, 0));
        send(new KeyEvent(now, now, KeyEvent.ACTION_UP, keycode, 0));
    }

    private static void send(KeyEvent e) {
        long now = SystemClock.uptimeMillis();
        KeyEvent k = new KeyEvent(now, now, e.getAction(), e.getKeyCode(), 0, e.getMetaState(),
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        try {
            inject.invoke(im, k, 0);   // 0 = async; order is kept
        } catch (Exception ignored) {
        }
    }
}
