package com.yuanyuan.spi.publish;

import java.util.Objects;

/**
 * 提供方侧的帖子引用（查状态、指标、删帖用）。
 *
 * @param id 提供方的帖子 id（聚合服务的 post id）
 * @param platform 平台
 */
public record ExternalPostRef(String id, Platform platform) {

    public ExternalPostRef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(platform, "platform");
        if (id.isBlank() || id.length() > 128) {
            throw new IllegalArgumentException("id must be 1..128 characters");
        }
    }
}
