package app.openremote;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.math.BigInteger;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;

/** Makes the Wi-Fi connection a TV file asks for, and keeps its pairing secrets in private storage. */
final class Wires {
    private Wires() {}

    static Wire make(Context c, Device d, String host) {
        final Wire.Secrets s = secrets(c, d);
        switch (d.driver()) {
            case "adb": return new AdbWire(c, host, d.wifi);
            case "samsung": {
                int port = d.wifi.optInt("port", 8002);
                return new SamsungWire(host, port, port != 8001, s);
            }
            case "lg": {
                int port = d.wifi.optInt("port", 3001);
                return new LgWire(host, port, port != 3000, s);
            }
            case "sony": return new SonyWire(host, d.wifi.optInt("port", 80), s);
            case "androidtv": {
                int port = d.wifi.optInt("port", 6466);
                return new AndroidTvWire(host, port, d.wifi.optInt("pair_port", port + 1), s, new PhoneKey(), Keys.ANDROID);
            }
            default: return null;
        }
    }

    private static SharedPreferences file(Context c, Device d) {
        return c.getSharedPreferences("secrets_" + d.id, Context.MODE_PRIVATE);
    }

    private static Wire.Secrets secrets(Context c, Device d) {
        final SharedPreferences p = file(c, d);
        return new Wire.Secrets() {
            @Override public String get(String n) { return p.getString(n, null); }
            @Override public void set(String n, String v) { p.edit().putString(n, v).apply(); }
        };
    }

    static void forget(Context c, Device d) { file(c, d).edit().clear().apply(); }

    /** The phone's own key for Android TV. It lives in Android's key store and cannot be copied out. */
    private static final class PhoneKey implements AndroidTvWire.Identity {
        private static final String ALIAS = "androidtv";

        private static synchronized KeyStore store() throws GeneralSecurityException, IOException {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(ALIAS)) return ks;
            long now = System.currentTimeMillis();
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setCertificateSubject(new X500Principal("CN=open-remote"))
                    .setCertificateSerialNumber(BigInteger.valueOf(1000))
                    .setCertificateNotBefore(new Date(now - 86400000L))
                    .setCertificateNotAfter(new Date(now + 3650 * 86400000L))
                    // TLS signs an already made digest, so NONE is needed besides the usual ones.
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA256,
                            KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(false)
                    .build());
            g.generateKeyPair();
            return ks;
        }

        @Override public RSAPublicKey publicKey() throws GeneralSecurityException, IOException {
            return (RSAPublicKey) store().getCertificate(ALIAS).getPublicKey();
        }

        /** Always offers this key: TVs name an issuer list that a self-made certificate is never on. */
        @Override public KeyManager[] keys() throws GeneralSecurityException, IOException {
            KeyStore ks = store();
            final PrivateKey key = (PrivateKey) ks.getKey(ALIAS, null);
            final X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
            return new KeyManager[]{new X509ExtendedKeyManager() {
                @Override public String[] getClientAliases(String t, Principal[] i) { return new String[]{ALIAS}; }
                @Override public String chooseClientAlias(String[] t, Principal[] i, Socket s) { return ALIAS; }
                @Override public String chooseEngineClientAlias(String[] t, Principal[] i, SSLEngine e) { return ALIAS; }
                @Override public String[] getServerAliases(String t, Principal[] i) { return null; }
                @Override public String chooseServerAlias(String t, Principal[] i, Socket s) { return null; }
                @Override public X509Certificate[] getCertificateChain(String a) { return new X509Certificate[]{cert}; }
                @Override public PrivateKey getPrivateKey(String a) { return key; }
            }};
        }
    }
}
