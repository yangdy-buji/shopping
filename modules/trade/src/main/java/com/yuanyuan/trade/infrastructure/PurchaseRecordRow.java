package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("purchase_record")
public class PurchaseRecordRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long limitId;
    public String windowKey;
    public String parentOrderNo;
    public String orderNo;
    public Long itemId;
    public Long offerId;
    public Long productId;
    public Long userId;
    public String addressHash;
    public String deviceHash;
    public String cardFingerprint;
    public BigDecimal quantity;
    public String status;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
