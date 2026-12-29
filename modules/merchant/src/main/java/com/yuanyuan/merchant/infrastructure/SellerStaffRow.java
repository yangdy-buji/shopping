package com.yuanyuan.merchant.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.merchant.api.SellerRole;
import java.time.LocalDateTime;

@TableName("seller_staff")
public class SellerStaffRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String loginEmail;
    public String name;
    public SellerRole role;
    public String status;
    public Integer sessionEpoch;
    public LocalDateTime lastLoginAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
