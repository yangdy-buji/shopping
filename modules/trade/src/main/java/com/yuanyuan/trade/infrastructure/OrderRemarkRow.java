package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 订单内部备注（order_remark，iteration-4 #336）。 */
@TableName("order_remark")
public class OrderRemarkRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String orderNo;
    public Long sellerId;
    public Long operatorId;
    public String content;
    public LocalDateTime createdAt;
}
