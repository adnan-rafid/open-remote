package app.openremote;

import static app.openremote.Proto.msg;

import java.io.FileInputStream;
import java.io.InputStream;
import java.net.Socket;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * A fake Android TV for trying the app on a real phone. Arguments: key store (password testonly), port.
 * Prints the pairing code and every key. Pairing is on port + 1.
 */
final class FakeAndroidTv {
    private static final String TAIL = "A1B2";
    private static volatile String paired;

    public static void main(String[] a) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (FileInputStream in = new FileInputStream(a[0])) { ks.load(in, "testonly".toCharArray()); }
        KeyManagerFactory f = KeyManagerFactory.getInstance("SunX509");
        f.init(ks, "testonly".toCharArray());
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(f.getKeyManagers(), new TrustManager[]{new X509ExtendedTrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] x, String t) {}
            @Override public void checkServerTrusted(X509Certificate[] x, String t) {}
            @Override public void checkClientTrusted(X509Certificate[] x, String t, Socket s) {}
            @Override public void checkServerTrusted(X509Certificate[] x, String t, Socket s) {}
            @Override public void checkClientTrusted(X509Certificate[] x, String t, SSLEngine e) {}
            @Override public void checkServerTrusted(X509Certificate[] x, String t, SSLEngine e) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        int port = Integer.parseInt(a[1]);
        RSAPublicKey me = (RSAPublicKey) ks.getCertificate("me").getPublicKey();
        serve(c, port + 1, s -> pair(s, me));
        serve(c, port, FakeAndroidTv::session);
        say("ready");
        Thread.sleep(Long.MAX_VALUE);
    }

    private interface Handler { void run(SSLSocket s) throws Exception; }

    private static synchronized void say(String s) { System.out.println(s); System.out.flush(); }

    private static void serve(SSLContext c, int port, Handler h) throws Exception {
        SSLServerSocket l = (SSLServerSocket) c.getServerSocketFactory().createServerSocket(port, 5, java.net.InetAddress.getByName("127.0.0.1"));
        l.setNeedClientAuth(true);
        new Thread(() -> {
            while (true) {
                try {
                    SSLSocket s = (SSLSocket) l.accept();
                    new Thread(() -> {
                        try (SSLSocket x = s) { x.startHandshake(); say("tls " + port + " " + x.getSession().getProtocol()); h.run(x); }
                        catch (Exception e) { say("end " + port + " " + e); }
                    }).start();
                } catch (Exception e) { say("accept " + e); return; }
            }
        }).start();
    }

    private static void send(SSLSocket s, Object... kv) throws Exception {
        s.getOutputStream().write(Proto.framed(msg(kv)));
        s.getOutputStream().flush();
    }

    private static String who(SSLSocket s) throws Exception {
        return ((RSAPublicKey) s.getSession().getPeerCertificates()[0].getPublicKey()).getModulus().toString(16);
    }

    private static void pair(SSLSocket s, RSAPublicKey me) throws Exception {
        InputStream in = s.getInputStream();
        int[] want = {10, 20, 30}, reply = {11, 20, 31};
        for (int i = 0; i < 3; i++) {
            if (!Proto.read(in).has(want[i])) throw new IllegalStateException("expected " + want[i]);
            if (i == 2) say("code " + code(s, me));
            send(s, 1, 2, 2, 200, reply[i], new byte[0]);
        }
        RSAPublicKey you = (RSAPublicKey) s.getSession().getPeerCertificates()[0].getPublicKey();
        byte[] got = Proto.read(in).sub(40).bytes(1);
        boolean ok = MessageDigest.isEqual(got, AndroidTvWire.secret(you, me, code(s, me)));
        if (ok) paired = who(s);
        say("paired " + ok);
        send(s, 1, 2, 2, ok ? 200 : 402, 41, msg(1, got));
    }

    private static String code(SSLSocket s, RSAPublicKey me) throws Exception {
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        for (RSAPublicKey k : new RSAPublicKey[]{(RSAPublicKey) s.getSession().getPeerCertificates()[0].getPublicKey(), me}) {
            for (java.math.BigInteger n : new java.math.BigInteger[]{k.getModulus(), k.getPublicExponent()}) {
                byte[] b = n.toByteArray();
                h.update(b, b[0] == 0 ? 1 : 0, b[0] == 0 ? b.length - 1 : b.length);
            }
        }
        h.update(new byte[]{(byte) 0xA1, (byte) 0xB2});
        return String.format("%02X", h.digest()[0]) + TAIL;
    }

    private static void session(SSLSocket s) throws Exception {
        if (!who(s).equals(paired)) { say("refused"); return; }
        send(s, 1, msg(1, 1023, 2, msg(1, "Fake")));
        send(s, 2, msg(1, 1023));
        send(s, 40, msg(1, 1));
        send(s, 50, msg(6, 100, 7, 20, 8, 0));
        Thread p = new Thread(() -> {
            try { for (int i = 1; ; i++) { Thread.sleep(5000); synchronized (s) { send(s, 8, msg(1, i, 2, 1)); } } }
            catch (Exception ignored) { }
        });
        p.setDaemon(true);
        p.start();
        for (InputStream in = s.getInputStream(); ; ) {
            Proto m = Proto.read(in);
            if (m.has(10)) {
                Proto k = m.sub(10);
                say("key " + k.num(1, -1) + " " + k.num(2, -1));
                if (k.num(1, 0) == 164) send(s, 50, msg(6, 100, 7, 20, 8, 1));
            } else if (m.has(21)) say("text " + m.sub(21).sub(3).sub(2).str(3));
            else if (m.has(90)) say("open " + m.sub(90).str(1));
            else if (m.has(9)) say("pong " + m.sub(9).num(1, -1));
        }
    }
}
