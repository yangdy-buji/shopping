package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** delivery_intercept 行（public 字段，列名下划线自动映射）。 */
@TableName("delivery_intercept")
public class InterceptRow {
    @TableId(type = IdType.INPUT)
    public String aftersaleNo;

    public String orderNo;
    public String result;
    public LocalDateTime createdAt;
}
