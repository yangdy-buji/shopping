package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("order_log")
public class OrderLogRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String orderNo;
    public String fromStatus;
    public String toStatus;
    public String event;
    public String operatorType;
    public Long operatorId;
    public String remark;
    public LocalDateTime createdAt;
}
