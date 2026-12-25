package app.openremote;

import static app.openremote.Proto.msg;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Android TV and Google TV through Google's own remote protocol (version 2). The TV shows a code
 * once; nothing has to be switched on in developer options.
 */
final class AndroidTvWire extends Wire {
    /** This phone's certificate. The TV remembers it as the paired remote. */
    interface Identity {
        KeyManager[] keys() throws GeneralSecurityException, IOException;
        RSAPublicKey publicKey() throws GeneralSecurityException, IOException;
    }

    private static final int SHORT = 3, START_LONG = 1, END_LONG = 2;
    private static final int FEATURES = 1 | 2 | 4 | 32 | 64 | 512;   // ping, key, typing, power, volume, app links

    private final String host;
    private final int port, pairPort;
    private final Secrets secrets;
    private final Identity me;
    private final Map<String, Integer> keys;

    private volatile SSLSocket s;
    private volatile Boolean muted;
    private volatile long imeCounter, fieldCounter;
    private volatile String field = "";
    private int active = FEATURES;

    /** @param keys key name to Android key code (spec/keys.json) */
    AndroidTvWire(String host, int port, int pairPort, Secrets secrets, Identity me, Map<String, Integer> keys) {
        this.host = host;
        this.port = port;
        this.pairPort = pairPort;
        this.secrets = secrets;
        this.me = me;
        this.keys = keys;
    }

    private KeyManager[] identity() throws IOException {
        try { return me.keys(); } catch (GeneralSecurityException e) { throw new IOException("This phone could not make its key", e); }
    }

    // ------------------------------------------------------------------ pairing

    @Override void pair(Ask ask) throws IOException {
        SSLSocket p = TvTls.connect(host, pairPort, identity());
        try {
            p.setSoTimeout(10000);
            byte[] enc = msg(1, 3, 2, 6);   // hexadecimal, 6 characters
            step(p, 10, msg(1, "atvremote", 2, "Open Remote"), 11);
            step(p, 20, msg(1, enc, 3, 1), 20);
            step(p, 30, msg(1, enc, 2, 1), 31);
            String code = ask.text("Type the 6-character code shown on the TV");
            if (code == null) throw new NeedsPairing("Pairing was cancelled");
            byte[] secret = secret(me.publicKey(), (RSAPublicKey) p.getSession().getPeerCertificates()[0].getPublicKey(), code.trim());
            step(p, 40, msg(1, secret), 41);
            secrets.set("paired", "yes");
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        } finally {
            p.close();
        }
    }

    private static void step(SSLSocket p, int field, byte[] body, int answer) throws IOException {
        p.getOutputStream().write(Proto.framed(msg(1, 2, 2, 200, field, body)));
        Proto m = Proto.read(p.getInputStream());
        if (m.num(2, 200) != 200 || !m.has(answer)) throw new NeedsPairing("The TV refused pairing. Try again.");
    }

    static byte[] secret(RSAPublicKey client, RSAPublicKey server, String code) throws IOException, GeneralSecurityException {
        if (!code.matches("[0-9A-Fa-f]{6}")) throw new NeedsPairing("The code has 6 characters, 0-9 and A-F");
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        for (RSAPublicKey k : new RSAPublicKey[]{client, server}) {
            h.update(plain(k.getModulus()));
            h.update(plain(k.getPublicExponent()));
        }
        int c = Integer.parseInt(code, 16);
        h.update(new byte[]{(byte) (c >> 8), (byte) c});
        byte[] d = h.digest();
        if ((d[0] & 255) != c >> 16) throw new NeedsPairing("That code is not right. Check it on the TV and try again.");
        return d;
    }

    /** Big-endian without the sign byte Java may add. */
    private static byte[] plain(BigInteger n) {
        byte[] b = n.toByteArray();
        return b[0] == 0 ? Arrays.copyOfRange(b, 1, b.length) : b;
    }

    // ------------------------------------------------------------------ session

    @Override void open() throws IOException {
        close();
        if (secrets.get("paired") == null) throw new NeedsPairing("This TV is not paired yet");
        final SSLSocket t;
        try {
            t = TvTls.connect(host, port, identity());
        } catch (SSLException e) {
            // Only a refusal means "pair again"; a TV that is starting up just hangs up.
            if (!refused(e)) throw e;
            throw new NeedsPairing("The TV forgot this phone. Pair again.");
        }
        t.setSoTimeout(20000);   // the TV pings every few seconds
        s = t;
        final CountDownLatch ready = new CountDownLatch(1);
        Thread r = new Thread(() -> listen(t, ready), "androidtv");
        r.setDaemon(true);
        r.start();
        boolean ok;
        try { ok = ready.await(8, TimeUnit.SECONDS); } catch (InterruptedException e) { ok = false; }
        if (!ok && s == t) {
            close();
            throw new IOException("The TV does not answer");
        }
        if (s != t) {   // it took the connection, then hung up on this phone
            close();
            throw new NeedsPairing("The TV did not accept this phone. Pair again.");
        }
    }

    private static boolean refused(Throwable e) {
        for (int i = 0; e != null && i < 5; i++, e = e.getCause()) {
            String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (m.contains("alert") || m.contains("certificate")) return true;
        }
        return false;
    }

    private void listen(SSLSocket t, CountDownLatch ready) {
        try {
            InputStream in = t.getInputStream();
            while (true) {
                Proto m = Proto.read(in);
                if (m.has(1)) {
                    active = (int) (FEATURES & m.sub(1).num(1, FEATURES));
                    write(t, msg(1, msg(1, active, 2, msg(3, 1, 4, "1", 5, "atvremote", 6, "1.0.0"))));
                } else if (m.has(2)) {
                    write(t, msg(2, msg(1, active)));
                } else if (m.has(8)) {
                    write(t, msg(9, msg(1, m.sub(8).num(1, 0))));
                } else if (m.has(40)) {
                    ready.countDown();
                } else if (m.has(50)) {
                    muted = m.sub(50).num(8, 0) != 0;
                } else if (m.has(21)) {
                    imeCounter = m.sub(21).num(1, 0);
                    fieldCounter = m.sub(21).num(2, 0);
                } else if (m.has(22)) {
                    field = m.sub(22).sub(2).str(2);
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        if (s == t) s = null;
        ready.countDown();
        try { t.close(); } catch (IOException ignored) { }
    }

    private synchronized void write(SSLSocket t, byte[] m) throws IOException {
        t.getOutputStream().write(Proto.framed(m));
        t.getOutputStream().flush();
    }

    private void send(byte[] m) throws IOException {
        if (!isOpen()) open();
        SSLSocket t = s;
        if (t == null) throw new IOException("TV closed the connection");
        write(t, m);
    }

    @Override boolean isOpen() { return s != null && !s.isClosed(); }

    @Override void close() {
        SSLSocket t = s;
        s = null;
        muted = null;
        if (t != null) try { t.close(); } catch (IOException ignored) { }
    }

    @Override boolean has(String key) { return keys.containsKey(key); }

    @Override void key(String key, long holdMs) throws IOException { code(keys.get(key), holdMs); }

    private void code(int c, long holdMs) throws IOException {
        if (holdMs <= 0) { send(msg(10, msg(1, c, 2, SHORT))); return; }
        send(msg(10, msg(1, c, 2, START_LONG)));
        sleep(holdMs);
        send(msg(10, msg(1, c, 2, END_LONG)));
    }

    @Override boolean canType() { return true; }

    /** Sends the whole field: the TV replaces its content with it. */
    @Override void type(String text) throws IOException {
        String all = field + text;
        int n = all.length();
        send(msg(21, msg(1, imeCounter, 2, fieldCounter, 3, msg(1, 1, 2, msg(1, n, 2, n, 3, all)))));
        field = all;
    }

    @Override void delete() throws IOException {
        if (!field.isEmpty()) field = field.substring(0, field.offsetByCodePoints(field.length(), -1));
        code(67, 0);
    }

    @Override void enter() throws IOException { code(66, 0); field = ""; }
    @Override Boolean muted() { return muted; }
    @Override boolean canLaunch() { return true; }
    /** @param open a link, for example https://www.youtube.com */
    @Override void launch(String open) throws IOException { send(msg(90, msg(1, open))); }
}
