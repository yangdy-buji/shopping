package com.yuanyuan.channel.tax.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 已提交（或提交中）的税务交易，按子单一条；冲回时据此找到 Stripe 交易与各行 original_line_item。 */
@TableName("tax_transaction")
public class TaxTransactionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String calculationId;
    public String orderNo;
    public String provider;
    public String providerTxnId;
    /** PENDING / COMMITTED */
    public String status;
    /** JSON：[{reference, lineItemId, amount, amountTax}]，金额为元（字符串）。 */
    public String lineItems;

    public BigDecimal shippingAmount;
    public BigDecimal shippingTax;
    public String currency;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
