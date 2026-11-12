package com.yuanyuan.fulfillment.api;

/** 打单失败原因（进入人工打单队列并展示给仓库）；AFTERSALE_HOLD / RISK_HOLD / DISPUTE_HOLD 为不满足自动条件的暂停原因。 */
public enum LabelFailReason {
    ADDRESS_INVALID,
    MISSING_WEIGHT,
    NO_PACKAGING,
    NO_RATE,
    INSUFFICIENT_BALANCE,
    CARRIER_REJECTED,
    PROVIDER_ERROR,
    RESTRICTED,
    AFTERSALE_HOLD,
    RISK_HOLD,
    /** 拒付暂停（迭代 4）。 */
    DISPUTE_HOLD;

    /**
     * 购买面单失败是否值得自动重试：余额不足、渠道异常（承运商临时错误）可重试；地址无效、缺重量、无箱规、无可用服务、承运商拒收、
     * 配送限制不可重试。正向自动打单（履约 LabelFailures）与售后退货面单补偿（变更 iteration-5 #711）共用这一份判定。
     */
    public boolean retryable() {
        return this == INSUFFICIENT_BALANCE || this == PROVIDER_ERROR;
    }

    /** 按名称解析；未知或为空返回 null。 */
    public static LabelFailReason parse(String name) {
        if (name == null) {
            return null;
        }
        for (LabelFailReason r : values()) {
            if (r.name().equals(name)) {
                return r;
            }
        }
        return null;
    }
}
