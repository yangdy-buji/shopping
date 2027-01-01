package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** instant_order 行（同城即时配送单，变更 cn-#170）；状态在 delivery_order.status。 */
@TableName("instant_order")
public class InstantOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String deliveryNo;
    public String orderNo;
    public Long sellerId;
    public Long buyerId;
    public Long storeId;
    public String storeName;
    public Integer distanceMeters;
    public LocalDateTime expectedReadyAt;
    public Integer packageCount;
    public LocalDateTime readyAt;
    public Long readyBy;
    public String dispatchNo;
    public Integer dispatchSeq;
    public String riderStatus;
    public String attention;
    public LocalDateTime attentionAt;
    public Boolean redial;
    public String cancelAftersaleNo;
    public LocalDateTime refundRequestedAt;
    public String refundNote;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
