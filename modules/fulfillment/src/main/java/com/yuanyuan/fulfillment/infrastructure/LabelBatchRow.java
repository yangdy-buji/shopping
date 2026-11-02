package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** label_print_batch 行（public 字段，列名下划线自动映射）。 */
@TableName("label_print_batch")
public class LabelBatchRow {
    @TableId(type = IdType.INPUT)
    public String batchNo;

    public Long sellerId;
    public String packageNos;
    public byte[] content;
    public Long createdBy;
    public LocalDateTime createdAt;
    public LocalDateTime expiresAt;
}
