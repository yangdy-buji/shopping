package com.yuanyuan.product.domain.review;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/** 评价的纯规则（迭代 5 切片 5B）：评分平均、昵称脱敏、图片 key 归属、正文长度、资格读时判定。 */
public final class ReviewRules {

    public static final int MAX_CONTENT = 4000;
    public static final int MAX_REPLY = 2000;
    public static final int MAX_MEDIA = 6;
    public static final long MAX_MEDIA_BYTES = 10L * 1024 * 1024;
    public static final List<String> MEDIA_TYPES = List.of("image/jpeg", "image/png", "image/webp");
    public static final String UPLOAD_PREFIX = "review-upload/";
    public static final String PUBLIC_PREFIX = "product/review/";
    public static final String DEFAULT_NAME = "Customer";

    private static final Pattern UPLOAD_ID = Pattern.compile("rvu_[0-9a-f]{32}");

    private ReviewRules() {}

    /** 平均分保留一位小数（HALF_UP）；无评价为 null。 */
    public static BigDecimal average(long ratingSum, long count) {
        if (count <= 0) {
            return null;
        }
        return BigDecimal.valueOf(ratingSum).divide(BigDecimal.valueOf(count), 1, RoundingMode.HALF_UP);
    }

    /**
     * 昵称脱敏（设计“展示：昵称脱敏”）：取第一个词，保留首尾字符、中间换成 ***（长度 ≤ 2 只留首字符）；
     * 看起来像邮箱或电话的昵称不展示，空昵称显示 Customer。
     */
    public static String maskNickname(String nickname) {
        if (nickname == null || nickname.isBlank()) {
            return DEFAULT_NAME;
        }
        String n = nickname.strip();
        if (n.contains("@") || n.replaceAll("[^0-9]", "").length() >= 7) {
            return DEFAULT_NAME;
        }
        String first = n.split("\\s+")[0];
        int[] cps = first.codePoints().toArray();
        if (cps.length == 0) {
            return DEFAULT_NAME;
        }
        if (cps.length <= 2) {
            return new String(cps, 0, 1) + "***";
        }
        return new String(cps, 0, 1) + "***" + new String(cps, cps.length - 1, 1);
    }

    /** 展示用的评价人名：没有可展示的昵称时按站点语言（库里仍存 Customer，cn-#76）。 */
    public static String displayName(String stored, boolean cn) {
        boolean none = stored == null || stored.isBlank() || DEFAULT_NAME.equals(stored);
        return none ? (cn ? "匿名用户" : DEFAULT_NAME) : stored;
    }

    /** 上传 key：review-upload/{userId}/rvu_{32 hex}。 */
    public static String uploadKey(long userId, String uploadId) {
        return UPLOAD_PREFIX + userId + "/" + uploadId;
    }

    /** key 是否为签发给该买家的上传（防止引用他人或任意对象，同售后凭证 S-03）。 */
    public static boolean ownsUploadKey(long userId, String key) {
        if (key == null) {
            return false;
        }
        String prefix = UPLOAD_PREFIX + userId + "/";
        return key.startsWith(prefix)
                && UPLOAD_ID.matcher(key.substring(prefix.length())).matches();
    }

    /** 正文：去首尾空白后 1–4000 字符。 */
    public static String normalizeContent(String content, int max) {
        if (content == null) {
            return null;
        }
        String c = content.strip();
        return c.isEmpty() || c.codePointCount(0, c.length()) > max ? null : c;
    }

    public static boolean validRating(int rating) {
        return rating >= 1 && rating <= 5;
    }

    /** 资格读时判定：未过期（expires_at 之前）且不是 EXPIRED。 */
    public static boolean open(String status, Instant expiresAt, Instant now) {
        return !"EXPIRED".equals(status) && expiresAt != null && now.isBefore(expiresAt);
    }
}
