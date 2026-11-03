package com.yuanyuan.product.application.review;

import com.yuanyuan.common.crypto.SecurityKeys;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 邀评邮件“不再邀请评价”一键链接的令牌（迭代 5 切片 5B，变更 iteration-5 #45）：{@code {userId}.{base64url(HMAC-SHA256(K, "REVIEW_OPTOUT|" + userId))}}，
 * K = HMAC-SHA256(shop.security.hmac-key, "yuanyuan:review-optout:v1")，与其他 HMAC 用途隔离。令牌只能做“退出邀评”一件事，不过期
 * （CAN-SPAM 要求退出链接至少 30 天有效）；常量时间比较。
 */
@Component
class ReviewInvitationTokens {

    private static final String ALG = "HmacSHA256";
    private static final byte[] LABEL = "yuanyuan:review-optout:v1".getBytes(StandardCharsets.UTF_8);

    private final ObjectProvider<SecurityKeys> keys;

    ReviewInvitationTokens(ObjectProvider<SecurityKeys> keys) {
        this.keys = keys;
    }

    String issue(long userId) {
        return userId + "." + sign(userId);
    }

    Optional<Long> verify(String token) {
        if (token == null || token.length() > 128) {
            return Optional.empty();
        }
        int dot = token.indexOf('.');
        if (dot <= 0) {
            return Optional.empty();
        }
        long userId;
        try {
            userId = Long.parseLong(token.substring(0, dot));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        if (userId <= 0) {
            return Optional.empty();
        }
        byte[] expected = sign(userId).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = token.substring(dot + 1).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual) ? Optional.of(userId) : Optional.empty();
    }

    private String sign(long userId) {
        byte[] derived = hmac(keys.getObject().hmacKey(), LABEL);
        byte[] mac = hmac(derived, ("REVIEW_OPTOUT|" + userId).getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac);
    }

    static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(ALG);
            mac.init(new SecretKeySpec(key, ALG));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
