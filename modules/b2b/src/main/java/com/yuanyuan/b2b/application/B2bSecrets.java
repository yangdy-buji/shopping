package com.yuanyuan.b2b.application;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.crypto.SecurityKeys;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** B2B 个人数据的加解密与索引用 HMAC。各用途带前缀，互不通用；邮箱索引不用裸哈希（邮箱可枚举）。 */
@Component
class B2bSecrets {

    private final ObjectProvider<SecretCipher> cipher;
    private final ObjectProvider<SecurityKeys> keys;

    B2bSecrets(ObjectProvider<SecretCipher> cipher, ObjectProvider<SecurityKeys> keys) {
        this.cipher = cipher;
        this.keys = keys;
    }

    /** null 与空串存 null。 */
    byte[] encrypt(String plain) {
        return plain == null || plain.isEmpty()
                ? null
                : cipher.getObject().encrypt(plain.getBytes(StandardCharsets.UTF_8));
    }

    String decrypt(byte[] secret) {
        return secret == null ? null : new String(cipher.getObject().decrypt(secret), StandardCharsets.UTF_8);
    }

    String emailHash(String email) {
        return hmac("email", email.strip().toLowerCase(Locale.ROOT));
    }

    String contactTokenHash(String token) {
        return hmac("contact-token", token);
    }

    /** 询盘确认链接的令牌由询盘号推出（密钥不出服务端）：监听器补投时是同一个，不会越签越多。 */
    String confirmToken(long inquiryId) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(HexFormat.of().parseHex(hmac("confirm-link", String.valueOf(inquiryId))));
    }

    String uploadTokenHash(String token) {
        return hmac("upload-token", token);
    }

    String companyKeyHash(String key) {
        return hmac("company", key);
    }

    String ipHash(String ip) {
        return ip == null || ip.isBlank() ? null : hmac("upload-ip", ip.strip());
    }

    String fingerprint(String canonical) {
        return hmac("inquiry", canonical);
    }

    private String hmac(String purpose, String value) {
        return Hashes.hmacSha256Hex(keys.getObject().hmacKey(), "b2b:" + purpose + ":" + value);
    }
}
