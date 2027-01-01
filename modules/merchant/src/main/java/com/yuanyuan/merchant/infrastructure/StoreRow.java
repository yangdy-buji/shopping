package com.yuanyuan.merchant.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** store 行（迭代 5 切片 5A）。 */
@TableName("store")
public class StoreRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String name;
    public String address;
    public String city;
    public String state;
    public String zip;
    public String timezone;
    public String status;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public String district;
    public String regionCode;
    public String phone;
    public String businessHours;
    public String staffedHours;
    public Long warehouseId;
    public Boolean pickupEnabled;
    public Boolean selfPickupEnabled;
    public Integer pickupPrepMinutes;
    public String pickupNote;
    public java.time.LocalTime pickupCutoffTime;
    public java.time.LocalTime pickupReadyTime;
    public java.math.BigDecimal longitude;
    public java.math.BigDecimal latitude;
    /** JSON 数组：照片对象 key。 */
    public String photos;

    public Boolean instantEnabled;
    /** JSON：{@link InstantSettingsJson}。 */
    public String instantSettings;
}
