package com.yuanyuan.notification.application;

import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.notification.api.PreferenceKey;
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
 * 邮件退订令牌（通知与统计 §4；变更 iteration-5 #152）：{@code {userId}.{m|r|b}.{base64url(HMAC-SHA256(K, "UNSUB|" + userId + "|" + topic))}}，
 * K = HMAC-SHA256(shop.security.hmac-key, "yuanyuan:unsubscribe:v1")，与其他 HMAC 用途隔离。令牌只能退订对应的一项（不能打开、不能读取账号信息），
 * 不过期（CAN-SPAM 要求退订方式至少 30 天有效，且已发出的邮件可能很久后才被点开）；常量时间比较；不含邮箱。
 */
@Component
class UnsubscribeTokens {

    private static final String ALG = "HmacSHA256";
    private static final byte[] LABEL = "yuanyuan:unsubscribe:v1".getBytes(StandardCharsets.UTF_8);
    private static final String MARKETING = "m";
    private static final String REVIEW = "r";
    private static final String BACK_IN_STOCK = "b";

    private final ObjectProvider<SecurityKeys> keys;

    UnsubscribeTokens(ObjectProvider<SecurityKeys> keys) {
        this.keys = keys;
    }

    String issue(long userId, PreferenceKey topic) {
        String code = code(topic);
        return userId + "." + code + "." + sign(userId, code);
    }

    Optional<Parsed> verify(String token) {
        if (token == null || token.length() > 128) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || !parts[0].matches("^[1-9][0-9]{0,18}$")) {
            return Optional.empty();
        }
        PreferenceKey topic = switch (parts[1]) {
            case MARKETING -> PreferenceKey.MARKETING_EMAIL;
            case REVIEW -> PreferenceKey.REVIEW_INVITATION_EMAIL;
            case BACK_IN_STOCK -> PreferenceKey.BACK_IN_STOCK_EMAIL;
            default -> null;
        };
        if (topic == null) {
            return Optional.empty();
        }
        long userId;
        try {
            userId = Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        byte[] expected = sign(userId, parts[1]).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = parts[2].getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual) ? Optional.of(new Parsed(userId, topic)) : Optional.empty();
    }

    private static String code(PreferenceKey topic) {
        return switch (topic) {
            case MARKETING_EMAIL -> MARKETING;
            case REVIEW_INVITATION_EMAIL -> REVIEW;
            case BACK_IN_STOCK_EMAIL -> BACK_IN_STOCK;
            default -> throw new IllegalArgumentException("no unsubscribe token for " + topic);
        };
    }

    private String sign(long userId, String code) {
        byte[] derived = hmac(keys.getObject().hmacKey(), LABEL);
        byte[] mac = hmac(derived, ("UNSUB|" + userId + "|" + code).getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac);
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(ALG);
            mac.init(new SecretKeySpec(key, ALG));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    record Parsed(long userId, PreferenceKey topic) {}
}
