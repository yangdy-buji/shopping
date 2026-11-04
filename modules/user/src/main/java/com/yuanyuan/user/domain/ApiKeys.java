package com.yuanyuan.user.domain;

import com.yuanyuan.common.crypto.Hashes;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 商家 API Key 的格式：{@code yy_live_<8 位小写字母数字>_<43 位 base64url 随机串>}。
 * 前 16 位（yy_live_xxxxxxxx）是可展示的前缀，用于定位记录；整串的 HMAC-SHA256 存库，明文不落库、不进日志。
 */
public final class ApiKeys {

    public static final String PREFIX_HEAD = "yy_live_";
    public static final int PREFIX_LENGTH = 16;
    private static final Pattern FORMAT = Pattern.compile("^yy_live_[a-z0-9]{8}_[A-Za-z0-9_-]{43}$");
    private static final char[] ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    public static final int DEFAULT_IDLE_REMINDER_DAYS = 90;

    private ApiKeys() {}

    /** 连续未使用达到提醒天数（从未用过的从创建时间算）：提醒任务与后台列表同一判定。 */
    public static boolean idle(Instant lastUsedAt, Instant createdAt, Instant now, int idleDays) {
        Instant since = lastUsedAt != null ? lastUsedAt : createdAt;
        return !since.plus(Duration.ofDays(idleDays)).isAfter(now);
    }

    public record Generated(String prefix, String plaintext) {}

    public static Generated generate() {
        StringBuilder p = new StringBuilder(PREFIX_HEAD);
        for (int i = 0; i < 8; i++) {
            p.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        String prefix = p.toString();
        return new Generated(prefix, prefix + "_" + Hashes.randomToken(32));
    }

    /** 格式正确时返回前缀；否则为空（不查库，防止无效请求打到数据库）。 */
    public static Optional<String> prefixOf(String presented) {
        if (presented == null || !FORMAT.matcher(presented).matches()) {
            return Optional.empty();
        }
        return Optional.of(presented.substring(0, PREFIX_LENGTH));
    }

    public static String hash(byte[] hmacKey, String plaintext) {
        return Hashes.hmacSha256Hex(hmacKey, "open-api-key:" + plaintext);
    }
}
