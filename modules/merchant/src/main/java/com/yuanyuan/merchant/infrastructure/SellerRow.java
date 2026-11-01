package com.yuanyuan.merchant.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("seller")
public class SellerRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String name;
    public String type;
    public String status;
}
