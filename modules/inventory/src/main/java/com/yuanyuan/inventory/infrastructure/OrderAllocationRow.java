package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("order_allocation")
public class OrderAllocationRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String parentOrderNo;
    public String orderNo;
    public Long itemId;
    public String itemType;
    public Long parentItemId;
    public Long sellerId;
    public Long offerId;
    public Long productId;
    public Long warehouseId;
    public BigDecimal quantity;
    public BigDecimal shippedQuantity;
    public BigDecimal releasedQuantity;
    public String status;
    public String sourceBizNo;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;

    /** 已扣减但尚未出库、也未释放的数量。 */
    public BigDecimal remainingCommitted() {
        return quantity.subtract(shippedQuantity).subtract(releasedQuantity);
    }
}
