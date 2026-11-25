package com.yuanyuan.chat.application;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.crypto.SecurityKeys;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 聊天正文的加解密与访客令牌。令牌 256 位随机，库里只存带用途前缀的 HMAC。 */
@Component
class ChatSecrets {

    private static final int TOKEN_BYTES = 32;
    private static final int TOKEN_LENGTH = 43;

    private final SecureRandom random = new SecureRandom();
    private final ObjectProvider<SecretCipher> cipher;
    private final ObjectProvider<SecurityKeys> keys;

    ChatSecrets(ObjectProvider<SecretCipher> cipher, ObjectProvider<SecurityKeys> keys) {
        this.cipher = cipher;
        this.keys = keys;
    }

    byte[] encrypt(String plain) {
        return plain == null ? null : cipher.getObject().encrypt(plain.getBytes(StandardCharsets.UTF_8));
    }

    String decrypt(byte[] secret) {
        return secret == null ? null : new String(cipher.getObject().decrypt(secret), StandardCharsets.UTF_8);
    }

    String newVisitorToken() {
        byte[] b = new byte[TOKEN_BYTES];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** 形状不对的令牌返回 null（不查库）。 */
    String visitorHash(String token) {
        if (token == null || token.length() != TOKEN_LENGTH) {
            return null;
        }
        return Hashes.hmacSha256Hex(keys.getObject().hmacKey(), "chat:visitor:" + token);
    }
}
