package app.openremote;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Cipher;

/**
 * This app's ADB RSA key (2048-bit, kept in the app's private files). Signs auth tokens
 * the way adbd expects (PKCS#1 v1.5 over a SHA-1 DigestInfo with the token as the hash)
 * and encodes the public key in Android's mincrypt format.
 */
final class AdbKey {
    private static final int KEY_BITS = 2048, WORDS = KEY_BITS / 32;
    private static final byte[] SHA1_PREFIX = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    private final PrivateKey priv;
    private final RSAPublicKey pub;

    private AdbKey(PrivateKey priv, RSAPublicKey pub) {
        this.priv = priv;
        this.pub = pub;
    }

    static synchronized AdbKey load(Context c) throws IOException {
        File fPriv = new File(c.getFilesDir(), "adbkey"), fPub = new File(c.getFilesDir(), "adbkey.pub");
        try {
            KeyFactory kf = KeyFactory.getInstance("RSA");
            if (fPriv.exists() && fPub.exists()) {
                return new AdbKey(kf.generatePrivate(new PKCS8EncodedKeySpec(readAll(fPriv))),
                        (RSAPublicKey) kf.generatePublic(new X509EncodedKeySpec(readAll(fPub))));
            }
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(KEY_BITS);
            KeyPair kp = g.generateKeyPair();
            writeAll(fPriv, kp.getPrivate().getEncoded());
            writeAll(fPub, kp.getPublic().getEncoded());
            return new AdbKey(kp.getPrivate(), (RSAPublicKey) kp.getPublic());
        } catch (GeneralSecurityException e) {
            throw new IOException("ADB key: " + e.getMessage());
        }
    }

    byte[] sign(byte[] token) throws IOException {
        try {
            int k = KEY_BITS / 8;
            byte[] block = new byte[k];
            int t = SHA1_PREFIX.length + token.length;
            block[0] = 0x00;
            block[1] = 0x01;
            for (int i = 2; i < k - t - 1; i++) block[i] = (byte) 0xFF;
            block[k - t - 1] = 0x00;
            System.arraycopy(SHA1_PREFIX, 0, block, k - t, SHA1_PREFIX.length);
            System.arraycopy(token, 0, block, k - token.length, token.length);
            Cipher c = Cipher.getInstance("RSA/ECB/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, priv);
            return c.doFinal(block);
        } catch (GeneralSecurityException e) {
            throw new IOException("ADB sign: " + e.getMessage());
        }
    }

    /** mincrypt RSAPublicKey struct, base64, plus " name\0". */
    byte[] publicKeyPayload() {
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger rr = BigInteger.ONE.shiftLeft(KEY_BITS).pow(2).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + WORDS * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(WORDS);
        b.putInt(n0inv.intValue());
        putWords(b, n);
        putWords(b, rr);
        b.putInt(pub.getPublicExponent().intValue());
        String s = Base64.encodeToString(b.array(), Base64.NO_WRAP) + " openremote@phone\0";
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static void putWords(ByteBuffer b, BigInteger v) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        for (int i = 0; i < WORDS; i++) b.putInt(v.shiftRight(32 * i).and(mask).intValue());
    }

    private static byte[] readAll(File f) throws IOException {
        byte[] d = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < d.length) {
                int n = in.read(d, off, d.length - off);
                if (n < 0) throw new IOException("short read");
                off += n;
            }
        }
        return d;
    }

    private static void writeAll(File f, byte[] d) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(d);
        }
    }
}
