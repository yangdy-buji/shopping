package com.yuanyuan.common.config;

/**
 * 开关判定上下文。规则可按用户白名单、商家、百分比灰度（按 subjectId 稳定分桶）判定；环境由应用自身配置决定。
 *
 * @param userId 买家或员工 id，未登录为 null
 * @param sellerId 商家 id，一期自营为 1；无关时为 null
 */
public record FlagContext(Long userId, Long sellerId) {

    private static final FlagContext EMPTY = new FlagContext(null, null);

    public static FlagContext empty() {
        return EMPTY;
    }

    public static FlagContext ofUser(long userId) {
        return new FlagContext(userId, null);
    }

    public static FlagContext ofSeller(long sellerId) {
        return new FlagContext(null, sellerId);
    }
}
