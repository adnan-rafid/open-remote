package app.openremote;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The few protobuf pieces the Android TV remote protocol needs. */
final class Proto {
    final Map<Integer, List<Object>> f = new HashMap<>();

    /** msg(number, value, number, value ...): Integer, Long, String, or byte[] (also a nested message). */
    static byte[] msg(Object... kv) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (int i = 0; i < kv.length; i += 2) {
            int n = (Integer) kv[i];
            Object v = kv[i + 1];
            if (v instanceof Number) {
                varint(o, n << 3);
                varint(o, ((Number) v).longValue());
            } else {
                byte[] b = v instanceof String ? ((String) v).getBytes(StandardCharsets.UTF_8) : (byte[]) v;
                varint(o, n << 3 | 2);
                varint(o, b.length);
                o.write(b, 0, b.length);
            }
        }
        return o.toByteArray();
    }

    static void varint(ByteArrayOutputStream o, long n) {
        while ((n & ~127L) != 0) { o.write((int) (n & 127 | 128)); n >>>= 7; }
        o.write((int) n);
    }

    /** One message with its length in front. */
    static byte[] framed(byte[] m) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(m.length + 3);
        varint(o, m.length);
        o.write(m, 0, m.length);
        return o.toByteArray();
    }

    static Proto read(InputStream in) throws IOException {
        long n = 0;
        for (int s = 0; ; s += 7) {
            int b = in.read();
            if (b < 0) throw new IOException("TV closed the connection");
            n |= (long) (b & 127) << s;
            if (b < 128) break;
            if (s > 28) throw new IOException("Unexpected data from the TV");
        }
        if (n > 1 << 20) throw new IOException("Message too large");
        byte[] d = new byte[(int) n];
        for (int i = 0; i < d.length; ) {
            int r = in.read(d, i, d.length - i);
            if (r < 0) throw new IOException("TV closed the connection");
            i += r;
        }
        return new Proto(d);
    }

    private final byte[] d;
    private int i;

    Proto(byte[] data) throws IOException {
        d = data;
        while (i < d.length) {
            long tag = vi();
            int kind = (int) (tag & 7);
            Object v;
            if (kind == 0) v = vi();
            else {
                long n = kind == 2 ? vi() : kind == 1 ? 8 : kind == 5 ? 4 : -1;
                if (n < 0 || n > d.length - i) throw new IOException("Unexpected data from the TV");
                v = java.util.Arrays.copyOfRange(d, i, i += (int) n);
            }
            f.computeIfAbsent((int) (tag >> 3), k -> new ArrayList<>()).add(v);
        }
    }

    private long vi() throws IOException {
        long n = 0;
        for (int s = 0; s < 64; s += 7) {
            if (i >= d.length) break;
            int b = d[i++];
            n |= (long) (b & 127) << s;
            if (b >= 0) return n;
        }
        throw new IOException("Unexpected data from the TV");
    }

    boolean has(int n) { return f.containsKey(n); }
    long num(int n, long otherwise) { return has(n) && f.get(n).get(0) instanceof Long ? (Long) f.get(n).get(0) : otherwise; }
    byte[] bytes(int n) { return has(n) && f.get(n).get(0) instanceof byte[] ? (byte[]) f.get(n).get(0) : new byte[0]; }
    String str(int n) { return new String(bytes(n), StandardCharsets.UTF_8); }
    Proto sub(int n) throws IOException { return new Proto(bytes(n)); }
}
