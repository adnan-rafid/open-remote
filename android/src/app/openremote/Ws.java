package app.openremote;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocket;

/** A small WebSocket client (RFC 6455). A reader thread answers pings and queues text messages. */
final class Ws {
    private static final int MAX = 16 << 20, QUEUE = 200;

    private final Socket s;
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom rnd = new SecureRandom();
    private final LinkedBlockingQueue<String> got = new LinkedBlockingQueue<>();
    private volatile boolean open = true;

    /** @param secrets where the TV's certificate is remembered (wss only) */
    Ws(String url, Wire.Secrets secrets, boolean pairing) throws IOException {
        URI u = URI.create(url);
        boolean tls = "wss".equals(u.getScheme());
        int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
        s = tls ? TvTls.connect(u.getHost(), port, null) : TvTls.plain(u.getHost(), port);
        try {
            if (tls) TvTls.check((SSLSocket) s, secrets, pairing);
            s.setSoTimeout(8000);
            in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            out = s.getOutputStream();
            byte[] k = new byte[16];
            rnd.nextBytes(k);
            String key = Base64.getEncoder().encodeToString(k);
            String path = (u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath())
                    + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
            out.write(("GET " + path + " HTTP/1.1\r\nHost: " + u.getHost() + ":" + port + "\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            String status = line(), l, accept = "";
            while (!(l = line()).isEmpty()) {
                if (l.regionMatches(true, 0, "Sec-WebSocket-Accept:", 0, 21)) accept = l.substring(21).trim();
            }
            if (!status.contains(" 101")) throw new IOException("TV refused the connection: " + status);
            if (!accept.equals(Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)))))
                throw new IOException("Not a WebSocket answer");
            s.setSoTimeout(0);
        } catch (IOException e) {
            s.close();
            throw e;
        } catch (GeneralSecurityException e) {
            s.close();
            throw new IOException(e);
        }
        Thread t = new Thread(this::read, "ws");
        t.setDaemon(true);
        t.start();
    }

    private String line() throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.readUnsignedByte()) != '\n') {
            if (b.length() > 8192) throw new IOException("Bad answer from the TV");
            if (c != '\r') b.append((char) c);
        }
        return b.toString();
    }

    private void read() {
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        try {
            while (true) {
                int a = in.readUnsignedByte(), b = in.readUnsignedByte(), op = a & 15;
                long n = b & 127;
                if (n == 126) n = in.readUnsignedShort();
                else if (n == 127) n = in.readLong();
                if (n < 0 || n + msg.size() > MAX) throw new IOException("Message too large");
                byte[] d = new byte[(int) n];
                in.readFully(d);
                if (op == 8) break;
                if (op == 9) send(10, d);
                else if (op <= 2) {
                    msg.write(d);
                    if ((a & 128) != 0) {
                        if (got.size() >= QUEUE) got.poll();
                        got.add(new String(msg.toByteArray(), StandardCharsets.UTF_8));
                        msg.reset();
                    }
                }
            }
        } catch (IOException ignored) {
        }
        open = false;
        got.add("");   // wakes a waiting recv
        try { s.close(); } catch (IOException ignored) { }
    }

    private synchronized void send(int op, byte[] d) throws IOException {
        ByteArrayOutputStream f = new ByteArrayOutputStream(d.length + 14);
        f.write(0x80 | op);
        if (d.length < 126) f.write(0x80 | d.length);
        else if (d.length < 65536) { f.write(0xFE); f.write(d.length >> 8); f.write(d.length); }
        else { f.write(0xFF); for (int i = 56; i >= 0; i -= 8) f.write((int) ((long) d.length >> i)); }
        byte[] m = new byte[4];
        rnd.nextBytes(m);
        f.write(m);
        for (int i = 0; i < d.length; i++) f.write(d[i] ^ m[i & 3]);
        out.write(f.toByteArray());
        out.flush();
    }

    void send(String text) throws IOException {
        if (!open) throw new IOException("TV closed the connection");
        send(1, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Next text message; SocketTimeoutException when none comes in time. */
    String recv(long ms) throws IOException {
        try {
            String m = got.poll(Math.max(1, ms), TimeUnit.MILLISECONDS);
            if (m == null) throw new SocketTimeoutException("The TV did not answer");
            if (m.isEmpty()) throw new IOException("TV closed the connection");
            return m;
        } catch (InterruptedException e) {
            throw new IOException(e);
        }
    }

    void clear() { if (open) got.clear(); }
    boolean isOpen() { return open; }

    void close() {
        open = false;
        try { send(8, new byte[0]); } catch (IOException ignored) { }
        try { s.close(); } catch (IOException ignored) { }
    }
}
