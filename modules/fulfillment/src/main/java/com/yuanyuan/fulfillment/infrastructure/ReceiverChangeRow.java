package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** delivery_receiver_change 行（public 字段，列名下划线自动映射）。 */
@TableName("delivery_receiver_change")
public class ReceiverChangeRow {
    public String changeNo;
    public String deliveryNo;
    public Integer newVersion;
    public LocalDateTime createdAt;
}
