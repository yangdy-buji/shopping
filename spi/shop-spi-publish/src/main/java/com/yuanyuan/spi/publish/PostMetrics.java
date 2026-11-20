package com.yuanyuan.spi.publish;

import java.time.Instant;
import java.util.Objects;

/**
 * 一条帖子的累计指标（平台不提供的项为 0）。
 *
 * @param impressions 曝光（播放 / 浏览 / 触达，取平台最接近的口径）
 * @param engagements 互动（赞、评论、分享、保存之和）
 * @param clicks 平台侧的外链点击
 * @param saves 保存 / 收藏
 * @param asOf 平台数据的时间
 */
public record PostMetrics(long impressions, long engagements, long clicks, long saves, Instant asOf) {

    public PostMetrics {
        if (impressions < 0 || engagements < 0 || clicks < 0 || saves < 0) {
            throw new IllegalArgumentException("metrics must not be negative");
        }
        Objects.requireNonNull(asOf, "asOf");
    }
}
