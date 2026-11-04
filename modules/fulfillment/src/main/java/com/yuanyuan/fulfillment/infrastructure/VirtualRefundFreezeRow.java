package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** virtual_refund_freeze 行（虚拟商品退款冻结；迭代 5 切片 5A）。 */
@TableName("virtual_refund_freeze")
public class VirtualRefundFreezeRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String aftersaleNo;
    public String orderNo;
    public Long itemId;
    public String refType;
    public String refNo;
    public Integer uses;
    public BigDecimal amount;
    public String currency;
    public String status;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
