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
    /** 供应商虚拟仓：供应商最近一次报告的可用数（供应链 S1）；其他仓为空。 */
    public BigDecimal extAvailable;
    /** 供应商虚拟仓：最近一次被采纳的同步报文观测时间（UTC）。 */
    public LocalDateTime extSyncedAt;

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
