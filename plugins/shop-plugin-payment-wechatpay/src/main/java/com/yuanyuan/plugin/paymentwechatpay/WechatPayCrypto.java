package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.pluginkit.RsaSha256;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 微信支付 APIv3 的签名、验签与回调解密（官方「签名生成」「签名验证」「回调报文解密」）。只用 JCA，不依赖微信 SDK。
 *
 * <ul>
 *   <li>请求签名串 {@code METHOD\nURL\nTIMESTAMP\nNONCE\nBODY\n}，SHA256withRSA（商户 API 私钥，PKCS#8 PEM），Base64
 *   <li>应答与回调验签串 {@code TIMESTAMP\nNONCE\nBODY\n}，用微信支付公钥（X.509 PEM）验 SHA256withRSA
 *   <li>回调 resource：AEAD_AES_256_GCM，密钥为 APIv3 密钥（32 字节），密文末 16 字节为认证标签
 * </ul>
 * 密钥与明文都不进日志与异常消息。
 */
final class WechatPayCrypto {

    static final String AUTH_SCHEMA = "WECHATPAY2-SHA256-RSA2048";

    private static final SecureRandom RANDOM = new SecureRandom();

    private WechatPayCrypto() {}

    /** 32 位十六进制随机串（nonce_str）。 */
    static String nonce() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return HexFormat.of().withUpperCase().formatHex(b);
    }

    static PrivateKey privateKey(String pem) {
        return RsaSha256.privateKey(pem, "merchant private key is not a PKCS#8 RSA PEM");
    }

    static PublicKey publicKey(String pem) {
        return RsaSha256.publicKey(pem, "wechatpay public key is not an X.509 RSA PEM");
    }

    static String sign(PrivateKey key, String message) {
        return RsaSha256.sign(key, message);
    }

    static boolean verify(PublicKey key, String message, String signatureBase64) {
        return RsaSha256.verify(key, message, signatureBase64);
    }

    /** 请求签名串（URL 为路径加查询串）。 */
    static String requestMessage(String method, String pathAndQuery, long timestamp, String nonce, String body) {
        return method + "\n" + pathAndQuery + "\n" + timestamp + "\n" + nonce + "\n" + (body == null ? "" : body)
                + "\n";
    }

    /** 应答与回调的验签串。 */
    static String responseMessage(String timestamp, String nonce, String body) {
        return timestamp + "\n" + nonce + "\n" + (body == null ? "" : body) + "\n";
    }

    static String authorization(
            String mchid, String serialNo, PrivateKey key, String method, String pathAndQuery, long ts, String body) {
        String nonce = nonce();
        String signature = sign(key, requestMessage(method, pathAndQuery, ts, nonce, body));
        return AUTH_SCHEMA + " mchid=\"" + mchid + "\",nonce_str=\"" + nonce + "\",signature=\"" + signature
                + "\",timestamp=\"" + ts + "\",serial_no=\"" + serialNo + "\"";
    }

    /** 解密回调 resource；APIv3 密钥不对或密文被改抛 {@link GeneralSecurityException}。 */
    static String decrypt(String apiV3Key, String associatedData, String nonce, String ciphertextBase64)
            throws GeneralSecurityException {
        byte[] key = apiV3Key.getBytes(StandardCharsets.UTF_8);
        if (key.length != 32) {
            throw new GeneralSecurityException("apiV3 key must be 32 bytes");
        }
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(
                Cipher.DECRYPT_MODE,
                new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        if (associatedData != null && !associatedData.isEmpty()) {
            c.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
        }
        byte[] plain;
        try {
            plain = c.doFinal(Base64.getDecoder().decode(ciphertextBase64));
        } catch (IllegalArgumentException e) {
            throw new GeneralSecurityException("ciphertext is not base64");
        }
        return new String(plain, StandardCharsets.UTF_8);
    }

    /** 测试与模拟服务用：按回调格式加密（与 {@link #decrypt} 对称）。 */
    static String encrypt(String apiV3Key, String associatedData, String nonce, String plaintext)
            throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(apiV3Key.getBytes(StandardCharsets.UTF_8), "AES"),
                new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        if (associatedData != null && !associatedData.isEmpty()) {
            c.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
        }
        return Base64.getEncoder().encodeToString(c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
    }

    /** 敏感字段加密（官方「敏感信息加密」）：RSAES-OAEP，SHA-1 与 MGF1，微信支付公钥，Base64。 */
    static String encryptField(PublicKey key, String plaintext) {
        try {
            Cipher c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");
            c.init(Cipher.ENCRYPT_MODE, key);
            return Base64.getEncoder().encodeToString(c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cannot encrypt sensitive field", e);
        }
    }

    static String sha256Hex(byte[] data) {
        return digestHex("SHA-256", data);
    }

    static String sha1Hex(byte[] data) {
        return digestHex("SHA-1", data);
    }

    private static String digestHex(String algorithm, byte[] data) {
        try {
            return HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance(algorithm).digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
