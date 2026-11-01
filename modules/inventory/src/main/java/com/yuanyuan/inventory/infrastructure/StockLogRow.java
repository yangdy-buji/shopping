package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("stock_log")
public class StockLogRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long sellerId;
    public Long offerId;
    public Long itemId;
    public Long warehouseId;
    public String bizType;
    public String bizNo;
    public BigDecimal deltaAvailable;
    public BigDecimal deltaLocked;
    public BigDecimal deltaCommitted;
    public BigDecimal deltaDefective;
    public BigDecimal afterAvailable;
    public BigDecimal afterLocked;
    public BigDecimal afterCommitted;
    public BigDecimal afterDefective;
    public BigDecimal unitCost;
    public String reason;
    public String operator;
    public LocalDateTime createdAt;
}
