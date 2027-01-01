package com.yuanyuan.spi.instant;

import java.util.Objects;

/** 下单结果：服务商已受理（开始找骑手）或明确拒绝（按原因码换运力、充值或告诉买家）。 */
public sealed interface InstantOrderOutcome {

    /** @param providerOrderNo 服务商单号（查单、取消用） */
    record Created(String providerOrderNo) implements InstantOrderOutcome {
        public Created {
            if (providerOrderNo == null || providerOrderNo.isBlank()) {
                throw new IllegalArgumentException("providerOrderNo is required");
            }
        }
    }

    /**
     * @param reason {@link InstantReasons}
     * @param message 给运营看的说明，不含个人信息
     */
    record Rejected(String reason, String message) implements InstantOrderOutcome {
        public Rejected {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
