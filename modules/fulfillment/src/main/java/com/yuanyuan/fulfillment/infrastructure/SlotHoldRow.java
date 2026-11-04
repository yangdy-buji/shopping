package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** slot_hold 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("slot_hold")
public class SlotHoldRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String holdNo;
    public Long slotId;
    public Long buyerId;
    public String checkoutToken;
    public String itemKey;
    public String parentOrderNo;
    public String orderNo;
    public String status;
    public LocalDateTime expiresAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
