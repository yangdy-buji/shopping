package com.yuanyuan.merchant.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.common.model.CooperationMode;

@TableName("seller")
public class SellerRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String name;
    public String type;
    public String status;
    public CooperationMode cooperationMode;
}
