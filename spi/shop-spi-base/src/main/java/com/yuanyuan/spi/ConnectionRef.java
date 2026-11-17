package com.yuanyuan.spi;

import java.util.Objects;

/**
 * 连接引用：一个提供方可以有多个连接（账号 + 环境），选中的连接 id 落在单据上，后续查询、取消、退款按它定向。只是引用，不含凭证。
 *
 * @param connectionId 平台登记的连接 id
 * @param accountRef 账号标识（外部账号 id 或别名，不是凭证）
 * @param environment 沙箱或生产
 */
public record ConnectionRef(String connectionId, String accountRef, Environment environment) {

    public enum Environment {
        SANDBOX,
        LIVE
    }

    public ConnectionRef {
        if (connectionId == null || connectionId.isBlank()) {
            throw new IllegalArgumentException("connectionId is required");
        }
        accountRef = accountRef == null ? "" : accountRef;
        Objects.requireNonNull(environment, "environment");
    }

    public boolean isLive() {
        return environment == Environment.LIVE;
    }
}
