package com.yuanyuan.common.testing;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

/** 软件模拟的通行密钥设备（ES256、attestation none），按 WebAuthn 规范拼出浏览器会提交的内容；各项可改成错误值来测拒绝。 */
public final class SoftAuthenticator {

    public static final int UP = 0x01;
    public static final int UV = 0x04;

    /** 开通时提交的内容。 */
    public record Attestation(byte[] clientDataJson, byte[] attestationObject) {}

    /** 登录时提交的内容。 */
    public record Assertion(byte[] clientDataJson, byte[] authenticatorData, byte[] signature) {}

    public final byte[] credentialId = new byte[32];
    public String rpId;
    public String origin;
    public int flags = UP | UV;
    public int signCount;
    private final KeyPair keys;

    public SoftAuthenticator(String rpId, String origin) {
        this.rpId = rpId;
        this.origin = origin;
        new SecureRandom().nextBytes(credentialId);
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            keys = g.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public Attestation create(byte[] challenge) {
        ByteArrayOutputStream credential = new ByteArrayOutputStream();
        credential.writeBytes(new byte[16]);
        credential.write(0);
        credential.write(credentialId.length);
        credential.writeBytes(credentialId);
        credential.writeBytes(coseKey());
        byte[] auth = authenticatorData(flags | 0x40, credential.toByteArray());

        ByteArrayOutputStream cbor = new ByteArrayOutputStream();
        cbor.write(0xA3);
        text(cbor, "fmt");
        text(cbor, "none");
        text(cbor, "attStmt");
        cbor.write(0xA0);
        text(cbor, "authData");
        cbor.write(0x59);
        cbor.write(auth.length >> 8);
        cbor.write(auth.length);
        cbor.writeBytes(auth);
        return new Attestation(clientData("webauthn.create", challenge), cbor.toByteArray());
    }

    public Assertion get(byte[] challenge) {
        byte[] client = clientData("webauthn.get", challenge);
        byte[] auth = authenticatorData(flags, new byte[0]);
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(keys.getPrivate());
            s.update(auth);
            s.update(sha256(client));
            return new Assertion(client, auth, s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] clientData(String type, byte[] challenge) {
        return ("{\"type\":\"" + type + "\",\"challenge\":\"" + b64(challenge) + "\",\"origin\":\"" + origin
                        + "\",\"crossOrigin\":false}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private byte[] authenticatorData(int flags, byte[] tail) {
        return ByteBuffer.allocate(37 + tail.length)
                .put(sha256(rpId.getBytes(StandardCharsets.UTF_8)))
                .put((byte) flags)
                .putInt(signCount)
                .put(tail)
                .array();
    }

    private byte[] coseKey() {
        ECPublicKey pub = (ECPublicKey) keys.getPublic();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // {1: 2 (EC2), 3: -7 (ES256), -1: 1 (P-256), -2: x, -3: y}
        out.writeBytes(new byte[] {(byte) 0xA5, 1, 2, 3, 0x26, 0x20, 1, 0x21, 0x58, 32});
        out.writeBytes(unsigned32(pub.getW().getAffineX()));
        out.writeBytes(new byte[] {0x22, 0x58, 32});
        out.writeBytes(unsigned32(pub.getW().getAffineY()));
        return out.toByteArray();
    }

    private static byte[] unsigned32(BigInteger v) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[32];
        int n = Math.min(raw.length, 32);
        System.arraycopy(raw, raw.length - n, out, 32 - n, n);
        return out;
    }

    private static void text(ByteArrayOutputStream out, String s) {
        out.write(0x60 + s.length());
        out.writeBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
