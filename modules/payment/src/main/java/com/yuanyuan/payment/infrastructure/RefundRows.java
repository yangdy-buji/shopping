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
        /** 业务身份：取原支付单的 biz_code（平台 SPI A4，platform-spi #17）。 */
        public String bizCode;

        public BigDecimal amount;
        public String currency;
        public String provider;
        /** 退款连接：取原交易的连接（平台 SPI 计划 M5，退款回到原连接；路由以 channel-payment 的绑定为准，这里是副本）。 */
        public String connectionId;

        public String refundMethod;
        public String channelRefundId;
        public String status;
        public String reason;
        public String failCode;
        public Integer attemptCount;
        /** 合单支付退的子单（pay_split，iteration-5 #1071）；其他为空。 */
        public String splitNo;
        /** 分账后退款时平台先退回给商家的服务费；还没算过为空。 */
        public BigDecimal giveBack;

        public Boolean giveBackDone;
        /** 线下退款（切片 P A17）：CHECK / BANK_TRANSFER、支票号或转账流水号、发起人与复核人。 */
        public String offlineChannel;

        public String offlineRef;
        public String offlineRemark;
        public Long offlineRequestedBy;
        public LocalDateTime offlineRequestedAt;
        public Long offlineApprovedBy;
        public LocalDateTime offlineReviewedAt;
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
        /** 渠道暂不可用后的自动重发次数（review 跟进 B）。 */
        public Integer retryCount;
        /** 下次自动重发时间（指数退避）。 */
        public LocalDateTime nextRetryAt;

        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
    }

    /** 退款异常待办（转人工），(refund_no, type) 唯一。 */
    public static class RefundExceptionRow {
        public Long id;
        public String refundNo;
        public String attemptNo;
        public String type;
        public String failCode;
        public BigDecimal amount;
        public String currency;
        public String status;
        public String resolution;
        public String remark;
        public Long resolvedBy;
        public LocalDateTime resolvedAt;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
        public Integer version;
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
        /** 日对账已匹配（切片 P A18）。 */
        public Boolean reconciled;

        public LocalDateTime occurredAt;
        public LocalDateTime createdAt;
    }
}
