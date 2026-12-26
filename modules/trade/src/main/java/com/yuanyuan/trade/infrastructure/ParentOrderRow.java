package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("parent_order")
public class ParentOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String parentOrderNo;
    public Long userId;
    public String source;
    public String bizType;
    public String cartItemIds;
    public String currency;
    public BigDecimal totalItemAmount;
    public BigDecimal totalDiscount;
    public BigDecimal totalFreight;
    public BigDecimal totalTax;
    public BigDecimal totalRegulatoryFee;
    public BigDecimal totalPayAmount;
    public Boolean taxEstimated;
    public String payStatus;
    public String payNo;
    public String paymentBrief;
    public LocalDateTime payDeadline;
    public LocalDateTime closeRetryAt;
    public Integer closeRetryCount;
    public LocalDateTime paidAt;
    public String submitToken;
    public String riskDecisionId;
    public String riskIdentity;
    public Integer addressChangeCount;
    public Boolean giftOrder;
    /** 下单时接受的 Terms of Use 版本（V202612218902；历史订单为 null）。 */
    public String termsVersion;

    public String extAttrs;

    /** 生效订单标的物化（order_tag 为准）。 */
    public String tags;

    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;
}
