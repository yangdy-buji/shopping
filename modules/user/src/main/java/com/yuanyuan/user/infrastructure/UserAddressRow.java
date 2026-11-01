package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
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
