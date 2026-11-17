package com.yuanyuan.config.api;

import java.time.Instant;

/**
 * 业务身份注册表的一行（平台 SPI 计划 A2）。
 *
 * @param parentCode 根为 {@code null}
 * @param status {@link #ACTIVE} / {@link #DISABLED}
 */
public record BizIdentityView(
        String code, String name, String parentCode, String status, int version, Instant updatedAt) {

    public static final String ACTIVE = "ACTIVE";
    public static final String DISABLED = "DISABLED";

    public boolean active() {
        return ACTIVE.equals(status);
    }
}
