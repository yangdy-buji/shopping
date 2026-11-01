package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("stock_adjustment")
public class StockAdjustmentRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String adjustmentNo;
    public Long sellerId;
    public Long warehouseId;
    public String type;
    public String status;
    public String requestId;
    public String remark;
    public String supplierName;
    public String poRef;
    public BigDecimal recoveryAmount;
    public Long operatorId;
    public LocalDateTime confirmedAt;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
