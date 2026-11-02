package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** tracking_event 行（public 字段，列名下划线自动映射）。 */
@TableName("tracking_event")
public class TrackingEventRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String carrierCode;
    public String trackingNo;
    public LocalDateTime eventTime;
    public String stdStatus;
    public String rawCode;
    public String description;
    public String location;
    public String zip;
    public Boolean signatureObtained;
    public Boolean deliveryPhoto;
    public String provider;
    public LocalDateTime createdAt;
}
