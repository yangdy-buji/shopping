package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** fulfillment_setting 行（public 字段，列名下划线自动映射）。 */
@TableName("fulfillment_setting")
public class FulfillmentSettingRow {
    @TableId(type = IdType.INPUT)
    public Long sellerId;

    public Boolean autoLabelEnabled;
    public Integer coolingMinutes;
    public String labelMode;
    public String shipTrigger;
    public Boolean showTrackingBeforePickup;
    /** 发货打单时通知快递员上门取件（cn-#119；中国站快递鸟，美国站提供方忽略）。 */
    public Boolean courierPickupEnabled;

    public Integer ruleVersion;
    public Integer version;
    public LocalDateTime updatedAt;
}
