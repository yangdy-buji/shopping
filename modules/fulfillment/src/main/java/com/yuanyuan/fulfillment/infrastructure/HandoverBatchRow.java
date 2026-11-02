package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** handover_batch 行（public 字段，列名下划线自动映射）。 */
@TableName("handover_batch")
public class HandoverBatchRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String batchNo;
    public Long sellerId;
    public Long warehouseId;
    public String carrierCode;
    public String providerHandoverId;
    public String documentUrl;
    public Integer packageCount;
    public LocalDate handoverDate;
    public Long createdBy;
    public LocalDateTime createdAt;
}
