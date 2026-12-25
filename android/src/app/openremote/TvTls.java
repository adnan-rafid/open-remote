package app.openremote;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * TLS to a TV. TVs sign their own certificates, so no authority can vouch for them. Instead the
 * certificate seen while pairing is remembered, and a saved token only goes to that same TV.
 */
final class TvTls {
    private TvTls() {}

    private static final class Any extends X509ExtendedTrustManager {
        @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
        @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
        @Override public void checkClientTrusted(X509Certificate[] c, String a, Socket s) {}
        @Override public void checkServerTrusted(X509Certificate[] c, String a, Socket s) {}
        @Override public void checkClientTrusted(X509Certificate[] c, String a, SSLEngine e) {}
        @Override public void checkServerTrusted(X509Certificate[] c, String a, SSLEngine e) {}
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }

    static Socket plain(String host, int port) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), 3000);
            s.setTcpNoDelay(true);
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    static SSLSocket connect(String host, int port, KeyManager[] keys) throws IOException {
        Socket s = plain(host, port);
        try {
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(keys, new TrustManager[]{new Any()}, null);
            SSLSocket t = (SSLSocket) c.getSocketFactory().createSocket(s, host, port, true);
            t.setSoTimeout(8000);
            t.startHandshake();
            t.setSoTimeout(0);
            return t;
        } catch (GeneralSecurityException e) {
            s.close();
            throw new IOException(e);
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    /** Remembers the TV while pairing; afterwards refuses any other certificate. Call before sending a secret. */
    static void check(SSLSocket s, Wire.Secrets secrets, boolean pairing) throws IOException {
        String now = fingerprint(s.getSession().getPeerCertificates()[0]);
        String known = secrets.get("certificate");
        if (pairing) secrets.set("certificate", now);
        else if (known != null && !known.equals(now)) {
            s.close();
            throw new Wire.NeedsPairing("This is not the TV that was paired, or it was reset. Pair again.");
        }
    }

    private static String fingerprint(Certificate c) throws IOException {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(c.getEncoded())) b.append(String.format("%02x", x));
            return b.toString();
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }
}
