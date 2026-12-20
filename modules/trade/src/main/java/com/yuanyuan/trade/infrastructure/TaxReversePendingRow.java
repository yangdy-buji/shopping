package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 估算税子单补算提交前的税务冲回待办（order_tax_reverse_pending，一次冲回一行）。 */
@TableName("order_tax_reverse_pending")
public class TaxReversePendingRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String orderNo;
    public String refNo;
    public String linesJson;
    public String status;
    public Integer attempts;
    public String lastError;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
