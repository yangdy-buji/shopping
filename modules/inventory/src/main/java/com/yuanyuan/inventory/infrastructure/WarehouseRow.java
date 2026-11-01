package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import java.time.LocalTime;

@TableName("warehouse")
public class WarehouseRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long sellerId;
    public String code;
    public String name;
    public String type;
    public String operatorType;
    public String country;
    public String state;
    public String city;
    public String postalCode;
    public String addressLine1;
    public String addressLine2;
    public String contactPhone;
    public String timezone;
    public LocalTime cutoffTime;
    public Integer handlingDays;
    /** JSON 数组 */
    public String capabilities;

    public Integer priority;
    public Boolean isDefault;
    public String status;
    public Integer version;
    public Boolean deleted;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
