package com.yuanyuan.spi.publish;

/**
 * 平台的每账号发帖配额（如 Instagram 100 / 24 小时、TikTok 约 15 / 天）。平台把每日上限设为它的一半（引流页「配额与成本护栏」）。
 *
 * @param postsPerDay 每账号每天可发的帖子数；0 表示没有公开配额（平台只按账号的 daily_cap）
 */
public record DailyCap(int postsPerDay) {

    public DailyCap {
        if (postsPerDay < 0) {
            throw new IllegalArgumentException("postsPerDay must not be negative");
        }
    }

    public static DailyCap of(int postsPerDay) {
        return new DailyCap(postsPerDay);
    }

    /** 平台可用的一半（至少 1）；没有公开配额时为 {@link Integer#MAX_VALUE}。 */
    public int half() {
        return postsPerDay == 0 ? Integer.MAX_VALUE : Math.max(1, postsPerDay / 2);
    }
}
