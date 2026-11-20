package com.yuanyuan.spi.publish;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 一次发布（一个变体发到一个平台账号）。
 *
 * @param idempotencyKey 幂等键 = 平台的变体 id（同一键重发返回同一帖子，不新建；≤ 64 字符）
 * @param platform 平台
 * @param accountRef 提供方侧的账号引用（聚合服务的账号 id；授权时由 {@link AccountLinkPort#linkedAccounts} 得到）；单账号提供方可为平台名
 * @param text 正文（含话题标签；Facebook / X 含链接）
 * @param media 媒体（顺序即发布顺序）
 * @param link 帖子的目标链接（Pinterest 的 pin 链接；可空）
 * @param title 标题（Pinterest pin 标题等；可空）
 * @param scheduledAt 希望的平台侧发布时间（可空 = 立即；一期平台自己排期，总是空）
 * @param draftToInbox 发到创作者草稿箱（TikTok 未审核应用）
 */
public record PublishRequest(
        String idempotencyKey,
        Platform platform,
        String accountRef,
        String text,
        List<MediaItem> media,
        String link,
        String title,
        Instant scheduledAt,
        boolean draftToInbox) {

    public static final int MAX_KEY_LENGTH = 64;

    public PublishRequest {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        if (idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("idempotencyKey must be 1.." + MAX_KEY_LENGTH + " characters");
        }
        Objects.requireNonNull(platform, "platform");
        Objects.requireNonNull(accountRef, "accountRef");
        text = text == null ? "" : text;
        media = media == null ? List.of() : List.copyOf(media);
    }

    public Optional<String> linkOpt() {
        return Optional.ofNullable(link).filter(s -> !s.isBlank());
    }

    /** 不含正文与链接（日志用）。 */
    @Override
    public String toString() {
        return "PublishRequest[key=" + idempotencyKey + ", platform=" + platform + ", media=" + media.size() + "]";
    }
}
