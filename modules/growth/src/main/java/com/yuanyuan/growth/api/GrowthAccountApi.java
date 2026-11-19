package com.yuanyuan.growth.api;

import java.time.Instant;
import java.util.List;

/**
 * 官方社媒账号（平台 SPI 计划 G2；授权与令牌在 G3）。新账号在 sys_config {@code growth.account.warmup-days}（缺省 21）天内只允许人工发
 * （引流页避坑：新账号先人工运营 2–4 周）。
 */
public interface GrowthAccountApi {

    List<AccountView> list();

    AccountView get(long accountId);

    AccountView create(SaveAccountCommand command);

    /** 条件更新（expectedVersion）；平台不能改。 */
    AccountView update(long accountId, int expectedVersion, SaveAccountCommand command);

    /**
     * @param handle 平台上的账号名（不带 @）
     * @param dailyCap 每日发帖上限（缺省 3；G3 按平台配额的一半封顶）
     * @param status ACTIVE / DISABLED
     * @param warmupUntil 预热截止（UTC，可空 = 新建时按 warmup-days 计算；运营可提前结束）
     */
    record SaveAccountCommand(
            Platform platform,
            String handle,
            String displayName,
            Integer dailyCap,
            String status,
            Instant warmupUntil,
            long operatorId) {}

    record AccountView(
            long accountId,
            Platform platform,
            String handle,
            String displayName,
            String providerCode,
            int dailyCap,
            String status,
            Instant warmupUntil,
            boolean warmingUp,
            Instant tokenExpiresAt,
            int version,
            Instant createdAt,
            Instant updatedAt) {}
}
