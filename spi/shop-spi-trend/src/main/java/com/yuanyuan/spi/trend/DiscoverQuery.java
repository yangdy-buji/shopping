package com.yuanyuan.spi.trend;

import java.util.Objects;

/**
 * 发现请求。来源自己的检索式、频道列表等放连接参数或来源配置（{@code ctx.settings()}）。
 *
 * @param region 地区（如 US）
 * @param window 统计窗口
 * @param pageSize 每页最多条数（1–200）
 */
public record DiscoverQuery(String region, Window window, int pageSize) {

    public DiscoverQuery {
        if (region == null || region.isBlank()) {
            throw new IllegalArgumentException("region is required");
        }
        Objects.requireNonNull(window, "window");
        if (pageSize < 1 || pageSize > 200) {
            throw new IllegalArgumentException("pageSize must be in 1..200");
        }
    }
}
