package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** work_order_proof 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("work_order_proof")
public class WorkOrderProofRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String workOrderNo;
    public String proofType;
    public String fileKey;
    public String content;
    public BigDecimal geoLat;
    public BigDecimal geoLng;
    public String operatorType;
    public String operatorId;
    public LocalDateTime createdAt;
}
