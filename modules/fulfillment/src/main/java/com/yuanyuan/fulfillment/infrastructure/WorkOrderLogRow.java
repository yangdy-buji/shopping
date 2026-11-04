package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** work_order_log 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("work_order_log")
public class WorkOrderLogRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String workOrderNo;
    public String fromStatus;
    public String toStatus;
    public String action;
    public String operatorType;
    public String operatorId;
    public String requestId;
    public String remark;
    public LocalDateTime createdAt;
}
