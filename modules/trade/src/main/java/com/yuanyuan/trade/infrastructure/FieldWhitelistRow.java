package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;


@TableName("checkout_field_whitelist")
public class FieldWhitelistRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String pathPattern;
    public String valueType;
    public Integer maxLength;
    public String valueRegex;
    public Boolean buyerVisible;
    public Boolean enabled;
}
