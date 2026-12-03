package com.yuanyuan.plugin.paymentwechatpay;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** 测试运行时生成的 RSA 密钥（不入库任何 PEM）。 */
final class TestKeys {

    static final KeyPair MERCHANT = generate();
    static final KeyPair PLATFORM = generate();
    static final String API_V3_KEY = "0123456789abcdef".repeat(2);

    private TestKeys() {}

    static KeyPair generate() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String privatePem(KeyPair k) {
        return pem("PRIVATE KEY", k.getPrivate().getEncoded());
    }

    static String publicPem(KeyPair k) {
        return pem("PUBLIC KEY", k.getPublic().getEncoded());
    }

    /** 按标签拼 PEM（运行时生成，避免字面量头部）。 */
    static String pem(String label, byte[] der) {
        String dashes = "-".repeat(5);
        return dashes + "BEGIN " + label + dashes + "\n"
                + Base64.getMimeEncoder().encodeToString(der) + "\n" + dashes + "END " + label + dashes + "\n";
    }
}
