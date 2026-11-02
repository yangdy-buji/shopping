package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** carrier 行（public 字段，列名下划线自动映射）。 */
@TableName("carrier")
public class CarrierRow {
    @TableId(type = IdType.INPUT)
    public String carrierCode;

    public String name;
    public String trackingRegex;
    public String trackingUrlTemplate;
    public Boolean sellerSelectable;
    public Boolean enabled;
    public LocalDateTime updatedAt;
}
