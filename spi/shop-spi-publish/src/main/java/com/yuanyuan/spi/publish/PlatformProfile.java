package com.yuanyuan.spi.publish;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * 提供方在一个平台上的能力与约束（引流页「发布 SPI 与排期发布」代码）。
 *
 * @param platform 平台
 * @param formats 支持的形态
 * @param maxTextLength 正文上限（字符）
 * @param maxMedia 每帖媒体数上限
 * @param aspectRatios 接受的比例
 * @param clickableLinkInPost 正文里的链接可点击（Instagram 为 false）
 * @param nativeScheduling 平台侧定时
 * @param draftToInbox 可发到创作者草稿箱（TikTok）
 * @param dailyCap 每账号配额
 * @param cost 费用
 */
public record PlatformProfile(
        Platform platform,
        Set<PostFormat> formats,
        int maxTextLength,
        int maxMedia,
        Set<AspectRatio> aspectRatios,
        boolean clickableLinkInPost,
        boolean nativeScheduling,
        boolean draftToInbox,
        DailyCap dailyCap,
        CostModel cost) {

    public PlatformProfile {
        Objects.requireNonNull(platform, "platform");
        formats = formats == null || formats.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(formats));
        aspectRatios =
                aspectRatios == null || aspectRatios.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(aspectRatios));
        Objects.requireNonNull(dailyCap, "dailyCap");
        Objects.requireNonNull(cost, "cost");
        if (maxTextLength <= 0 || maxMedia < 0) {
            throw new IllegalArgumentException("maxTextLength must be positive and maxMedia not negative");
        }
    }
}
