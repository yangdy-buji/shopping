package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** pickup_order 行（门店自提单，变更 cn-#144）；状态在 delivery_order.status。 */
@TableName("pickup_order")
public class PickupOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String deliveryNo;
    public String orderNo;
    public Long sellerId;
    public Long buyerId;
    public Long storeId;
    public String storeName;
    public BigDecimal payAmount;
    public String currency;

    @com.baomidou.mybatisplus.annotation.TableField("phone_last4_hash")
    public String phoneLast4Hash;

    public LocalDateTime expectedReadyAt;
    public Integer pickupSeq;
    public Integer activeSeq;
    public Integer packageCount;
    public String labelTokenHash;
    public String codeHash;
    public byte[] codeCipher;
    public Boolean selfService;
    public LocalDateTime readyAt;
    public Long readyBy;
    public LocalDateTime holdFrom;
    public Integer holdDays;
    public Integer extendedDays;
    public LocalDateTime holdUntil;
    public LocalDateTime remindedAt;
    public LocalDateTime expirePendingAt;
    public String cancelAftersaleNo;
    public LocalDateTime cancelRequestedAt;
    public LocalDateTime refundRequestedAt;
    public String refundReason;
    public String refundNote;
    public LocalDateTime handedOverAt;
    public String handedMethod;
    public Long handedBy;
    public String handedNote;
    /** 到店须补的差价（实际偏重），买家扫店内收款码支付，不经过平台；没有为空。 */
    public BigDecimal dueAmount;

    /** 买家可以自己取消到这个时刻（截单）；为空不限。 */
    public LocalDateTime cancelUntil;

    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
