package com.yuanyuan.payment.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 商家收款账户与转账的行对象（iteration-5 #1068）。 */
public final class SellerPayoutRows {

    private SellerPayoutRows() {}

    /** pay_seller_account。 */
    public static class AccountRow {
        public Long sellerId;
        public String provider;
        public String channelAccountId;
        public String status;
        public String requirements;
        public LocalDateTime checkedAt;
    }

    /** pay_seller_transfer。 */
    public static class TransferRow {
        public Long id;
        public String transferNo;
        public String kind;
        public String requestNo;
        public String bizNo;
        public Long sellerId;
        public String provider;
        public String channelAccountId;
        public String sourceChannelId;
        public BigDecimal amount;
        public String currency;
        public String status;
        public Integer attempt;
        public Integer sends;
        public String channelId;
        public String failCode;
        public Long createdBy;
        public LocalDateTime finishedAt;
        public LocalDateTime createdAt;
    }
}
