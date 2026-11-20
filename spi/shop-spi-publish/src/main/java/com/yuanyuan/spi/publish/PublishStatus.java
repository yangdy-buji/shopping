package com.yuanyuan.spi.publish;

import java.time.Duration;
import java.util.Objects;

/**
 * 帖子当前状态（{@link PublisherProvider#status}）。
 *
 * @param state 状态
 * @param url 平台帖子地址（PUBLISHED 时尽量给）
 * @param platformPostId 平台帖子 id
 * @param reasonCode FAILED 时的原因码（{@link PublishReasons}）
 * @param message FAILED 时平台的说明
 * @param retryAfter PENDING 时建议多久后再查
 */
public record PublishStatus(
        State state, String url, String platformPostId, String reasonCode, String message, Duration retryAfter) {

    public enum State {
        PUBLISHED,
        PENDING,
        FAILED,
        DELETED,
        NOT_FOUND
    }

    public PublishStatus {
        Objects.requireNonNull(state, "state");
        retryAfter = retryAfter == null ? Duration.ofMinutes(1) : retryAfter;
    }

    public static PublishStatus published(String url, String platformPostId) {
        return new PublishStatus(State.PUBLISHED, url, platformPostId, null, null, null);
    }

    public static PublishStatus pending(Duration retryAfter) {
        return new PublishStatus(State.PENDING, null, null, null, null, retryAfter);
    }

    public static PublishStatus failed(String reasonCode, String message) {
        return new PublishStatus(State.FAILED, null, null, reasonCode, message, null);
    }

    public static PublishStatus notFound() {
        return new PublishStatus(State.NOT_FOUND, null, null, null, null, null);
    }
}
