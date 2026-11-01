package com.yuanyuan.payment.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 退款单、退款尝试、已消费渠道事件与资金流水的行对象。 */
public final class RefundRows {

    private RefundRows() {}

    public static class RefundOrderRow {
        public Long id;
        public String refundNo;
        public String payNo;
        public String txnNo;
        public String bizType;
        public String bizNo;
        public BigDecimal amount;
        public String currency;
        public String provider;
        public String refundMethod;
        public String channelRefundId;
        public String status;
        public String reason;
        public String failCode;
        public Integer attemptCount;
        public LocalDateTime finishedAt;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
        public Integer version;
    }

    public static class RefundAttemptRow {
        public Long id;
        public String attemptNo;
        public String refundNo;
        public Integer seq;
        public String channelRefundId;
        public String status;
        public String failCode;
        public Boolean permanentFailure;
        public Long operatorId;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
    }

    public static class ChannelEventRow {
        public Long id;
        public String provider;
        public String eventId;
        public String eventType;
        public String rawType;
        public String payload;
        public String processStatus;
        public String processNote;
        public Integer retryCount;
        public LocalDateTime receivedAt;
        public LocalDateTime processedAt;
    }

    public static class PayFlowRow {
        public Long id;
        public String flowNo;
        public String type;
        public Integer direction;
        public BigDecimal amount;
        public String currency;
        public String provider;
        public String channelRef;
        public String balanceTxnId;
        public String payNo;
        public String bizNo;
        public LocalDateTime occurredAt;
        public LocalDateTime createdAt;
    }
}
