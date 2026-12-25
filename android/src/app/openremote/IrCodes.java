package app.openremote;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;

/**
 * Infrared frames from the `ir` part of a TV file: on and off times in microseconds, starting with
 * on. No Android classes; tools/tests compares every frame with the Python reference.
 */
final class IrCodes {
    private IrCodes() {}

    /** @return the frame, or null when the file has no code for the key */
    static int[] frame(JSONObject ir, String key, boolean held) throws JSONException {
        Object v = key == null ? null : ir.getJSONObject("keys").opt(key);
        if (v == null) return null;
        String kind = ir.getString("protocol");
        if (kind.equals("raw")) {
            JSONArray a = (JSONArray) v;
            int[] p = new int[a.length()];
            for (int i = 0; i < p.length; i++) p[i] = a.getInt(i);
            return p;
        }
        if (kind.equals("sirc")) {
            String[] f = ((String) v).split(":");
            return repeat(sirc(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2])), 45000, held ? 22 : 3);
        }
        int addr = Integer.decode(ir.getString("address")), cmd = Integer.decode((String) v);
        switch (kind) {
            case "nec": {
                int[] p = distance(9000, addr, cmd);
                return held ? necRepeats(p, 9) : p;
            }
            case "samsung": return repeat(distance(4500, addr, cmd), 108000, held ? 9 : 1);
            case "rc5": return repeat(rc5(addr, cmd), 113778, held ? 9 : 1);
            case "rc6": return repeat(rc6(addr, cmd), 106560, held ? 9 : 1);
            default: throw new JSONException("Unknown IR protocol " + kind);
        }
    }

    static int carrier(JSONObject ir) {
        String k = ir.optString("protocol");
        return ir.optInt("carrier", k.equals("sirc") ? 40000 : k.startsWith("rc") ? 36000 : 38000);
    }

    private static int sum(int[] p) { int s = 0; for (int v : p) s += v; return s; }

    /** The frame n times, one every period. */
    private static int[] repeat(int[] f, int period, int n) {
        int[] p = new int[(f.length + 1) * n - 1];
        for (int i = 0; i < n; i++) {
            System.arraycopy(f, 0, p, i * (f.length + 1), f.length);
            if (i < n - 1) p[i * (f.length + 1) + f.length] = period - sum(f);
        }
        return p;
    }

    private static int[] distance(int gapAfterHead, int addr, int cmd) {
        int[] bytes = {addr & 255, addr >> 8 & 255, cmd & 255, ~cmd & 255};
        int[] p = new int[67];
        p[0] = gapAfterHead == 9000 ? 9000 : 4500;
        p[1] = 4500;
        int i = 2;
        for (int b : bytes) for (int bit = 0; bit < 8; bit++) {
            p[i++] = 560;
            p[i++] = (b >> bit & 1) == 1 ? 1690 : 560;
        }
        p[i] = 560;
        return p;
    }

    /** A held NEC key is one frame, then a short repeat code every 108 ms. */
    private static int[] necRepeats(int[] f, int n) {
        int[] p = Arrays.copyOf(f, f.length + 4 * n);
        int i = f.length;
        p[i++] = 108000 - sum(f);
        for (int r = 0; r < n; r++) {
            p[i++] = 9000;
            p[i++] = 2250;
            p[i++] = 560;
            if (r < n - 1) p[i++] = 108000 - 11810;
        }
        return p;
    }

    private static int[] sirc(int bits, int device, int cmd) {
        int v = cmd | device << 7;
        int[] p = new int[2 + bits * 2 - 1];
        p[0] = 2400;
        p[1] = 600;
        for (int b = 0; b < bits; b++) {
            p[2 + b * 2] = (v >> b & 1) == 1 ? 1200 : 600;
            if (b < bits - 1) p[3 + b * 2] = 600;
        }
        return p;
    }

    /** Joins equal neighbours: levels holds +units for on and -units for off. */
    private static int[] join(int[] levels, int n, int unit) {
        int[] p = new int[n];
        int len = 0, sign = 0;
        for (int i = 0; i < n; i++) {
            int v = levels[i];
            if (len == 0 && v < 0) continue;
            if (Integer.signum(v) == sign) p[len - 1] += Math.abs(v) * unit;
            else { p[len++] = Math.abs(v) * unit; sign = Integer.signum(v); }
        }
        return Arrays.copyOf(p, len % 2 == 1 ? len : len - 1);
    }

    private static int[] rc5(int addr, int cmd) {
        int bits = 1 << 13 | ((cmd & 64) == 0 ? 1 << 12 : 0) | (addr & 31) << 6 | cmd & 63;
        int[] l = new int[28];
        for (int i = 0; i < 14; i++) {
            boolean one = (bits >> 13 - i & 1) == 1;
            l[i * 2] = one ? -1 : 1;
            l[i * 2 + 1] = one ? 1 : -1;
        }
        return join(l, 28, 889);
    }

    private static int[] rc6(int addr, int cmd) {
        int[] l = new int[2 + 21 * 2];
        l[0] = 6;
        l[1] = -2;
        int bits = 1 << 20 | (addr & 255) << 8 | cmd & 255;   // start, mode 000, toggle 0, address, command
        for (int i = 0; i < 21; i++) {
            int w = i == 4 ? 2 : 1;
            boolean one = (bits >> 20 - i & 1) == 1;
            l[2 + i * 2] = one ? w : -w;
            l[3 + i * 2] = one ? -w : w;
        }
        return join(l, l.length, 444);
    }
}
