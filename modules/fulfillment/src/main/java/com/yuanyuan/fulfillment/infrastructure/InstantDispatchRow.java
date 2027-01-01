package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** instant_dispatch 行（叫一次骑手一行，变更 cn-#170）。 */
@TableName("instant_dispatch")
public class InstantDispatchRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String dispatchNo;
    public String deliveryNo;
    public String status;
    public String provider;
    public String providerOrderNo;
    public String courier;
    public BigDecimal quotedPrice;
    public BigDecimal cost;
    public BigDecimal penalty;
    public BigDecimal bookedCost;
    public String currency;
    public String reason;
    public LocalDateTime statusAt;
    public LocalDateTime waitingSince;
    public LocalDateTime nextActionAt;
    public LocalDateTime cancelRequestedAt;
    public LocalDateTime endedAt;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
