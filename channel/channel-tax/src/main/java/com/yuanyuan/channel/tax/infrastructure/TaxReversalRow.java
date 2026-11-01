package com.yuanyuan.channel.tax.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 税务冲回，按退款单号幂等。 */
@TableName("tax_reversal")
public class TaxReversalRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String refundNo;
    public String orderNo;
    public Long taxTransactionId;
    public String providerReversalId;
    /** FULL / PARTIAL */
    public String mode;
    /** PENDING / COMPLETED */
    public String status;

    public BigDecimal taxableAmount;
    public BigDecimal taxAmount;
    public String currency;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
