package com.yuanyuan.pluginkit;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * SHA256withRSA 签名与验签，以及 PEM 密钥解析（支付宝 RSA2、微信支付 API v3 共用）。
 *
 * <p>密钥既可以是带 PEM 头尾的多行文本，也可以是不带头尾的单行 Base64（支付宝开放平台给的格式），字面量 {@code \n} 也接受。
 * 解析失败时抛 {@link IllegalArgumentException}，消息由调用方给出（不含密钥内容）。
 */
public final class RsaSha256 {

    private static final String ALGORITHM = "SHA256withRSA";

    private RsaSha256() {}

    /** PKCS#8 RSA 私钥；不是时抛 {@link IllegalArgumentException}(errorMessage)。 */
    public static PrivateKey privateKey(String pem, String errorMessage) {
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pemBody(pem, "PRIVATE KEY")));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException(errorMessage);
        }
    }

    /** X.509（SubjectPublicKeyInfo）RSA 公钥；不是时抛 {@link IllegalArgumentException}(errorMessage)。 */
    public static PublicKey publicKey(String pem, String errorMessage) {
        try {
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(pemBody(pem, "PUBLIC KEY")));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException(errorMessage);
        }
    }

    private static byte[] pemBody(String pem, String label) {
        if (pem == null) {
            throw new IllegalArgumentException("missing");
        }
        String body = pem.replace("-----BEGIN " + label + "-----", "")
                .replace("-----END " + label + "-----", "")
                .replace("-----BEGIN RSA " + label + "-----", "")
                .replace("-----END RSA " + label + "-----", "")
                .replace("\\n", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }

    /** 对 UTF-8 文本签名，返回 Base64。 */
    public static String sign(PrivateKey key, String content) {
        try {
            Signature s = Signature.getInstance(ALGORITHM);
            s.initSign(key);
            s.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("sign failed", e);
        }
    }

    /** 验签：签名为空、不是 Base64 或不匹配都返回 false，不抛异常。 */
    public static boolean verify(PublicKey key, String content, String signatureBase64) {
        if (signatureBase64 == null || signatureBase64.isBlank()) {
            return false;
        }
        try {
            Signature s = Signature.getInstance(ALGORITHM);
            s.initVerify(key);
            s.update(content.getBytes(StandardCharsets.UTF_8));
            return s.verify(Base64.getDecoder().decode(signatureBase64.trim()));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }
}
