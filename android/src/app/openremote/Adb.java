package app.openremote;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Minimal ADB-over-TCP client. Some TVs ask for no auth;
 * others ask for RSA auth, answered with this app's own key ({@link AdbKey}). The
 * first connection to a secure device shows "Allow USB debugging?" on its screen.
 * Not thread-safe: use from one worker thread.
 */
final class Adb {
    private static final int A_CNXN = 0x4e584e43, A_OPEN = 0x4e45504f, A_OKAY = 0x59414b4f;
    private static final int A_WRTE = 0x45545257, A_CLSE = 0x45534c43, A_AUTH = 0x48545541;
    private static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSAPUBLICKEY = 3;
    // We accept 256 KB packets (a raw 1080p screenshot is 8 MB); what we send stays within
    // the device's own limit from its CNXN reply.
    private static final int VERSION = 0x01000001, MAX_DATA = 256 * 1024;
    // Some TVs' adbd serves one network client at a time; a second client gets no reply
    // at all, so give up fast and let the caller fall back to IR.
    private static final int HELLO_TIMEOUT_MS = 1500, READ_TIMEOUT_MS = 5000, ACCEPT_TIMEOUT_MS = 60000;

    private final String host;
    private final int port;
    private final AdbKey key;
    private Socket socket;
    private DataInputStream in;
    private OutputStream out;
    private int nextLocal = 1;
    private int peerMax = 4096;

    Adb(String hostPort, AdbKey key) {
        String h = hostPort.trim();
        int p = 5555;
        int colon = h.lastIndexOf(':');
        if (colon > 0) {
            try { p = Integer.parseInt(h.substring(colon + 1)); } catch (NumberFormatException ignored) {}
            h = h.substring(0, colon);
        }
        host = h;
        port = p;
        this.key = key;
    }

    /** This phone's address on the device's network (the end of our adb socket). */
    java.net.InetAddress localAddress() {
        return socket != null ? socket.getLocalAddress() : null;
    }

    boolean connected() {
        return socket != null && socket.isConnected() && !socket.isClosed();
    }

    void connect() throws IOException {
        close();
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 2500);
        s.setSoTimeout(HELLO_TIMEOUT_MS);
        s.setTcpNoDelay(true);
        socket = s;
        in = new DataInputStream(s.getInputStream());
        out = s.getOutputStream();
        write(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
        boolean signed = false;
        while (true) {
            Msg m;
            try {
                m = read();
            } catch (SocketTimeoutException e) {
                close();
                throw new IOException(signed ? "Not allowed on the device's screen"
                        : "No ADB reply (another phone or PC may be connected)");
            }
            if (m.cmd == A_CNXN) {
                peerMax = Math.max(4096, m.arg1);
                s.setSoTimeout(READ_TIMEOUT_MS);
                return;
            }
            if (m.cmd != A_AUTH || m.arg0 != AUTH_TOKEN || key == null) {
                close();
                throw new IOException(m.cmd == A_AUTH ? "Device asks for ADB authorization" : "Unexpected ADB reply");
            }
            if (!signed) {
                write(A_AUTH, AUTH_SIGNATURE, 0, key.sign(m.data));
                s.setSoTimeout(READ_TIMEOUT_MS);
                signed = true;
            } else {
                // Key not known yet: offer it; the device shows the allow prompt.
                write(A_AUTH, AUTH_RSAPUBLICKEY, 0, key.publicKeyPayload());
                s.setSoTimeout(ACCEPT_TIMEOUT_MS);
            }
        }
    }

    /** Opens a stream to a service ("exec:sh", "shell:ls"). Returns {local, remote}. */
    int[] open(String service) throws IOException {
        int local = nextLocal++;
        write(A_OPEN, local, 0, (service + "\0").getBytes(StandardCharsets.UTF_8));
        Msg m = awaitFor(local, null);
        if (m.cmd != A_OKAY) throw new IOException("Service refused: " + service);
        return new int[]{local, m.arg0};
    }

    /** Writes to an open stream and waits for the device to take it. */
    void send(int[] stream, byte[] data) throws IOException {
        write(A_WRTE, stream[0], stream[1], data);
        Msg m = awaitFor(stream[0], null);
        if (m.cmd != A_OKAY) throw new IOException("Stream closed");
    }

    void closeStream(int[] stream) {
        try { write(A_CLSE, stream[0], stream[1], null); } catch (IOException ignored) {}
    }

    /** Runs one shell command and returns its output. */
    String shell(String command) throws IOException {
        if (!connected()) connect();
        int[] st = open("shell:" + command);
        StringBuilder result = new StringBuilder();
        while (true) {
            Msg m = awaitFor(st[0], result);
            if (m.cmd == A_CLSE) {
                write(A_CLSE, st[0], st[1], null);
                return result.toString();
            }
        }
    }

    /** Runs a command through `exec:` and returns its raw stdout (binary-safe, no tty). */
    byte[] execBytes(String command) throws IOException {
        if (!connected()) connect();
        int[] st = open("exec:" + command);
        java.io.ByteArrayOutputStream outBuf = new java.io.ByteArrayOutputStream();
        int saved = socket.getSoTimeout();
        socket.setSoTimeout(15000);   // screencap can take over a second
        try {
            while (true) {
                Msg m = read();
                if (m.cmd == A_WRTE) {
                    write(A_OKAY, m.arg1, m.arg0, null);
                    if (m.arg1 == st[0]) outBuf.write(m.data, 0, m.data.length);
                } else if (m.cmd == A_CLSE && m.arg1 == st[0]) {
                    write(A_CLSE, st[0], st[1], null);
                    return outBuf.toByteArray();
                }
            }
        } finally {
            if (socket != null) socket.setSoTimeout(saved);
        }
    }

    /** adb sync SEND: copies bytes to a file on the device. */
    void push(byte[] data, String path, int mode) throws IOException {
        if (!connected()) connect();
        int[] st = open("sync:");
        String spec = path + "," + mode;
        byte[] specB = spec.getBytes(StandardCharsets.UTF_8);
        send(st, syncHeader("SEND", specB.length, specB));
        int off = 0;
        while (off < data.length) {
            int n = Math.min(Math.min(peerMax, 64 * 1024) - 8, data.length - off);
            byte[] chunk = new byte[n];
            System.arraycopy(data, off, chunk, 0, n);
            send(st, syncHeader("DATA", n, chunk));
            off += n;
        }
        // reply: "OKAY" + 0, or "FAIL" + len + message; it can arrive before our DONE is acked
        StringBuilder reply = new StringBuilder();
        write(A_WRTE, st[0], st[1], syncHeader("DONE", (int) (System.currentTimeMillis() / 1000), null));
        while (reply.length() < 8) {
            Msg m = read();
            if (m.cmd == A_WRTE) {
                write(A_OKAY, m.arg1, m.arg0, null);
                if (m.arg1 == st[0]) reply.append(new String(m.data, StandardCharsets.ISO_8859_1));
            } else if (m.cmd == A_CLSE && m.arg1 == st[0]) {
                break;
            }
        }
        write(A_CLSE, st[0], st[1], null);
        if (!reply.toString().startsWith("OKAY")) throw new IOException("push failed: " + reply);
    }

    private static byte[] syncHeader(String id, int arg, byte[] payload) {
        int len = payload == null ? 0 : payload.length;
        ByteBuffer b = ByteBuffer.allocate(8 + len).order(ByteOrder.LITTLE_ENDIAN);
        b.put(id.getBytes(StandardCharsets.US_ASCII)).putInt(arg);
        if (len > 0) b.put(payload);
        return b.array();
    }

    /**
     * Reads until a message for this local stream arrives. Output (WRTE) on any stream is
     * acknowledged; output for this stream is appended to {@code sink} when given.
     */
    private Msg awaitFor(int local, StringBuilder sink) throws IOException {
        while (true) {
            Msg m = read();
            if (m.cmd == A_WRTE) {
                write(A_OKAY, m.arg1, m.arg0, null);
                if (m.arg1 == local && sink != null) sink.append(new String(m.data, StandardCharsets.UTF_8));
                continue;
            }
            if (m.arg1 == local && (m.cmd == A_OKAY || m.cmd == A_CLSE)) return m;
        }
    }

    void close() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        socket = null;
        in = null;
        out = null;
    }

    private void write(int cmd, int arg0, int arg1, byte[] data) throws IOException {
        int len = data == null ? 0 : data.length;
        int sum = 0;
        for (int i = 0; i < len; i++) sum += data[i] & 0xFF;
        ByteBuffer b = ByteBuffer.allocate(24 + len).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(cmd).putInt(arg0).putInt(arg1).putInt(len).putInt(sum).putInt(~cmd);
        if (len > 0) b.put(data);
        out.write(b.array());
        out.flush();
    }

    private Msg read() throws IOException {
        byte[] h = new byte[24];
        in.readFully(h);
        ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = b.getInt();
        m.arg0 = b.getInt();
        m.arg1 = b.getInt();
        int len = b.getInt();
        if (len < 0 || len > 1 << 20) throw new IOException("Bad ADB packet");
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    private static final class Msg {
        int cmd, arg0, arg1;
        byte[] data;
    }
}
