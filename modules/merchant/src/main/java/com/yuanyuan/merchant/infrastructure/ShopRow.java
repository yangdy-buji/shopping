package com.yuanyuan.merchant.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("shop")
public class ShopRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String name;
    public String logoUrl;
    public String status;
}
