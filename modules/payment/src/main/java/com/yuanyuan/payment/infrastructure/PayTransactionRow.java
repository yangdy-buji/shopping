package com.yuanyuan.payment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("pay_transaction")
public class PayTransactionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String txnNo;
    public String payNo;
    public String provider;
    public String method;
    public String channelPaymentId;
    public String channelChargeId;
    public String balanceTxnId;
    public String clientSecretEnc;
    public Integer attemptNo;
    public String cardFingerprint;
    public String cardBrand;
    public String cardLast4;
    public BigDecimal amount;
    public String currency;
    public String status;
    public BigDecimal refundedAmount;
    public BigDecimal refundingAmount;
    public BigDecimal disputeLostAmount;
    public Boolean refundHold;
    public String failCode;
    public String channelFailCode;
    public String clientIp;
    public String sessionId;
    public String confirmTokenHash;
    public LocalDateTime confirmSubmittedAt;
    public LocalDateTime succeededAt;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;
}
