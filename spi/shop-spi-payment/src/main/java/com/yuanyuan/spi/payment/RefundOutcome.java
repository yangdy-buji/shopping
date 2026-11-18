package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.util.Objects;

/** 退款结果（密封类型）。渠道明确拒绝（超过可退期限、超额）是 {@link Failed}，不抛异常。 */
public sealed interface RefundOutcome
        permits RefundOutcome.Pending, RefundOutcome.Succeeded, RefundOutcome.Failed, RefundOutcome.Canceled {

    /** 渠道退款号；渠道同步拒绝时可能为空。 */
    String channelRefundId();

    Money amount();

    RefundStatus status();

    /** 渠道失败原因原文；只有失败与取消可能有。 */
    default String channelFailCode() {
        return null;
    }

    record Pending(String channelRefundId, Money amount) implements RefundOutcome {
        public RefundStatus status() {
            return RefundStatus.PENDING;
        }
    }

    record Succeeded(String channelRefundId, Money amount) implements RefundOutcome {
        public RefundStatus status() {
            return RefundStatus.SUCCEEDED;
        }
    }

    record Failed(String channelRefundId, Money amount, String channelFailCode) implements RefundOutcome {
        public RefundStatus status() {
            return RefundStatus.FAILED;
        }
    }

    record Canceled(String channelRefundId, Money amount, String channelFailCode) implements RefundOutcome {
        public RefundStatus status() {
            return RefundStatus.CANCELED;
        }
    }

    /** 按渠道状态构造；失败码只在失败与取消时保留。 */
    static RefundOutcome of(RefundStatus status, String channelRefundId, Money amount, String channelFailCode) {
        return switch (Objects.requireNonNull(status, "status")) {
            case PENDING -> new Pending(channelRefundId, amount);
            case SUCCEEDED -> new Succeeded(channelRefundId, amount);
            case FAILED -> new Failed(channelRefundId, amount, channelFailCode);
            case CANCELED -> new Canceled(channelRefundId, amount, channelFailCode);
        };
    }
}
