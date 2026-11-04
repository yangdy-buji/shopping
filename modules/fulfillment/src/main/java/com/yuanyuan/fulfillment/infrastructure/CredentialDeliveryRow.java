package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** credential_delivery 行（凭证发放记录；迭代 5 切片 5A）。 */
@TableName("credential_delivery")
public class CredentialDeliveryRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String deliveryNo;
    public String fulfillmentNo;
    public String orderNo;
    public Long itemId;
    public Integer unitSeq;
    public Long buyerId;
    public Long sellerId;
    public Long offerId;
    public String title;
    public String source;
    public String credentialRef;
    public String channel;
    public BigDecimal payAmount;
    public BigDecimal refundedAmount;
    public String currency;
    public String status;
    public String refundFrom;
    public LocalDateTime sentAt;
    public LocalDateTime firstViewedAt;
    public Integer viewCount;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
