package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("user_address")
public class UserAddressRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long userId;
    public String receiverName;
    public String phone;
    public String country;
    public String region;
    public String city;
    /** 区 / 县（中国地址），美国站为空。 */
    public String district;
    /** 行政区划代码（中国地址），美国站为空。 */
    public String regionCode;
    /** 买家标的地图位置（gcj02，cn-#170）；改地址没带时要能清成空。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    public BigDecimal longitude;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    public BigDecimal latitude;

    public String addressLine1;
    public String addressLine2;
    public String postalCode;
    public Boolean verified;
    public Boolean isPoBox;
    public Boolean isMilitary;
    public Boolean residential;
    public String normalizedHash;
    public Boolean isDefault;
    public Boolean deleted;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
