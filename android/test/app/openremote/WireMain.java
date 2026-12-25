package app.openremote;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.security.KeyStore;
import java.security.interfaces.RSAPublicKey;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;

/**
 * Drives one wire from the lines on standard input; used by tools/tests/test_java.py.
 * Arguments: driver, port, pairing port, key store. Answers "ok ...", "pair ..." or "err ...".
 */
final class WireMain {
    public static void main(String[] a) throws Exception {
        final Map<String, String> kept = new HashMap<>();
        Wire.Secrets sec = new Wire.Secrets() {
            @Override public String get(String n) { return kept.get(n); }
            @Override public void set(String n, String v) { kept.put(n, v); }
        };
        int port = Integer.parseInt(a[1]);
        Wire w;
        if (a[0].equals("samsung")) w = new SamsungWire("127.0.0.1", port, false, sec);
        else if (a[0].equals("samsung-tls")) w = new SamsungWire("127.0.0.1", port, true, sec);
        else if (a[0].equals("lg")) w = new LgWire("127.0.0.1", port, false, sec);
        else if (a[0].equals("sony")) w = new SonyWire("127.0.0.1", port, sec);
        else {
            final KeyStore ks = KeyStore.getInstance("PKCS12");
            try (FileInputStream in = new FileInputStream(a[3])) { ks.load(in, "testonly".toCharArray()); }
            Map<String, Integer> keys = new HashMap<>();
            keys.put("home", 3);
            keys.put("ok", 23);
            w = new AndroidTvWire("127.0.0.1", port, Integer.parseInt(a[2]), sec, new AndroidTvWire.Identity() {
                @Override public KeyManager[] keys() throws java.security.GeneralSecurityException {
                    KeyManagerFactory f = KeyManagerFactory.getInstance("SunX509");
                    f.init(ks, "testonly".toCharArray());
                    return f.getKeyManagers();
                }
                @Override public RSAPublicKey publicKey() throws java.security.GeneralSecurityException {
                    return (RSAPublicKey) ks.getCertificate("me").getPublicKey();
                }
            }, keys);
        }
        final BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        for (String l; (l = in.readLine()) != null; ) {
            String[] c = l.split(" ");
            String r = "";
            try {
                switch (c[0]) {
                    case "pair": w.pair(q -> {
                        System.out.println("ask");
                        try { return in.readLine(); } catch (java.io.IOException e) { return null; }
                    }); break;
                    case "open": w.open(); break;
                    case "close": w.close(); break;
                    case "key": w.key(c[1], Long.parseLong(c[2])); break;
                    case "mouse": w.mouse(Integer.parseInt(c[1]), Integer.parseInt(c[2]), 0, Integer.parseInt(c[3])); break;
                    case "type": w.type(c[1]); break;
                    case "delete": w.delete(); break;
                    case "launch": w.launch(c[1]); break;
                    case "muted": r = "" + w.muted(); break;
                    case "apps": for (Wire.App x : w.apps()) r += x.open + "=" + x.name + ";"; break;
                    case "forget": kept.remove(c[1]); break;
                    case "secret": r = "" + kept.get(c[1]); break;
                    default: throw new IllegalArgumentException(l);
                }
                System.out.println(("ok " + r).trim());
            } catch (Wire.NeedsPairing e) {
                System.out.println("pair " + e.getMessage());
            } catch (java.io.IOException e) {
                System.out.println("err " + e);
            }
        }
        w.close();
        System.exit(0);
    }
}
