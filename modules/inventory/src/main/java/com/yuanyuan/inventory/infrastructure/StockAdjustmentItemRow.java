package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;

@TableName("stock_adjustment_item")
public class StockAdjustmentItemRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String adjustmentNo;
    public Long offerId;
    public BigDecimal quantity;
    public BigDecimal unitCost;
    public BigDecimal beforeAvailable;
    public BigDecimal afterAvailable;
}
