package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.inventory.domain.StockLevels;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("stock")
public class StockRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long sellerId;
    public Long offerId;
    public Long productId;
    public Long warehouseId;
    public BigDecimal available;
    public BigDecimal locked;
    public BigDecimal committed;
    public BigDecimal defective;
    public BigDecimal safetyStock;
    public BigDecimal lowStockThreshold;
    public Boolean inStock;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;

    public StockLevels levels() {
        return new StockLevels(available, locked, committed, defective, safetyStock);
    }

    public void set(StockLevels l) {
        available = l.available();
        locked = l.locked();
        committed = l.committed();
        defective = l.defective();
        safetyStock = l.safetyStock();
    }
}
