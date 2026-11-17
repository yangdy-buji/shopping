package com.yuanyuan.spi;

import com.yuanyuan.common.Money;

/**
 * 限流与费用预算（评审 A9：外部服务的积分、配额与按次费用统一用它计量，按能力、业务包、业务身份归集）。业务包知道每个接口的成本，平台知道每个连接的总额度。
 */
public interface CallBudget {

    /**
     * 申请额度。
     *
     * @param operation 接口名，如 {@code product/query}
     * @param units 本次消耗的额度单位（如 CJ 积分、请求数），不能为负
     * @return 额度不足为 false：业务包应放弃本次调用并抛 {@link SpiException.Kind#QUOTA_EXHAUSTED}
     */
    boolean tryAcquire(String operation, long units);

    /** 记录按次计费的实际花费（AI 调用、带链接帖子等）。 */
    void recordCost(String operation, Money cost);

    /** 不限额、不计费（测试与无计费的内部提供方）。 */
    static CallBudget unlimited() {
        return Unlimited.INSTANCE;
    }

    /** 申请额度，不足时直接抛 {@link SpiException.Kind#QUOTA_EXHAUSTED}。 */
    default void acquire(String operation, long units) {
        if (!tryAcquire(operation, units)) {
            throw SpiException.quotaExhausted("budget exhausted: " + operation);
        }
    }

    enum Unlimited implements CallBudget {
        INSTANCE;

        @Override
        public boolean tryAcquire(String operation, long units) {
            if (units < 0) {
                throw new IllegalArgumentException("units must not be negative");
            }
            return true;
        }

        @Override
        public void recordCost(String operation, Money cost) {
            // 不计费
        }
    }
}
