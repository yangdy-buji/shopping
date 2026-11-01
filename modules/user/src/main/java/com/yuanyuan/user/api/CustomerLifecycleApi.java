package com.yuanyuan.user.api;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;

/**
 * 买家生命周期查询（用户“生命周期”CustomerLifecycleApi；调用方：营销新客优惠判定，本地缓存，收到 CustomerLifecycleChanged 失效）。
 * 迭代 3 契约补齐：营销的新人券（AudienceRule.newBuyerOnly）依赖本接口，但用户模块不在迭代 3 的切片内，实现归属待协调（变更 iteration-3 #29）；
 * 未提供实现时营销按“非新客”处理（与用户服务不可用时的降级口径一致），其他优惠照常。
 */
public interface CustomerLifecycleApi {

    /** 无记录按 NEW 返回。 */
    CustomerLifecycleView get(long userId);

    Map<Long, CustomerLifecycleView> batchGet(Collection<Long> userIds);

    record CustomerLifecycleView(
            long userId, CustomerStage stage, Instant firstPaidAt, Instant lastPaidAt, int paidOrderCount) {}
}
