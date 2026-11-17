package com.yuanyuan.payment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("pay_order")
public class PayOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String payNo;
    public String parentOrderNo;
    public String bizType;
    /** 业务身份（父单身份，平台 SPI A4，platform-spi #16）；旧版本写入的行为空串，由交易侧回填任务补齐。 */
    public String bizCode;

    public String payerType;
    public Long userId;
    public BigDecimal amount;
    public String currency;
    public String status;
    public String paidTxnNo;
    public BigDecimal paidAmount;
    public BigDecimal refundedAmount;
    public LocalDateTime expireAt;
    public LocalDateTime paidAt;
    public LocalDateTime closedAt;
    public String closeReason;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;
}
