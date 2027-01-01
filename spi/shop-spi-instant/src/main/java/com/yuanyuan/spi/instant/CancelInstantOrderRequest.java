package com.yuanyuan.spi.instant;

import java.util.Objects;

/**
 * 取消或取消试算。
 *
 * @param note 补充说明（原因为 {@link Reason#OTHER} 时给服务商看），不得含个人信息，可空
 */
public record CancelInstantOrderRequest(String providerOrderNo, By by, Reason reason, String note) {

    /** 谁要求取消。 */
    public enum By {
        BUYER,
        PLATFORM,
        MERCHANT
    }

    /** 为什么取消。 */
    public enum Reason {
        /** 买家计划有变。 */
        CHANGED_MIND,
        /** 地址、电话等信息填错。 */
        WRONG_INFO,
        /** 骑手要求取消。 */
        RIDER_REQUEST,
        /** 缺货等原因，门店给不出货。 */
        OUT_OF_STOCK,
        /** 等太久。 */
        TOO_SLOW,
        /** 没有骑手接单。 */
        NO_RIDER,
        OTHER
    }

    public CancelInstantOrderRequest {
        if (providerOrderNo == null || providerOrderNo.isBlank()) {
            throw new IllegalArgumentException("providerOrderNo is required");
        }
        Objects.requireNonNull(by, "by");
        Objects.requireNonNull(reason, "reason");
    }
}
