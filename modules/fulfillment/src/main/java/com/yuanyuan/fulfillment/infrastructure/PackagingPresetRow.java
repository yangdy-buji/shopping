package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;

/** packaging_preset 行（public 字段，列名下划线自动映射）。 */
@TableName("packaging_preset")
public class PackagingPresetRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String code;
    public String name;
    public BigDecimal lengthIn;
    public BigDecimal widthIn;
    public BigDecimal heightIn;
    public BigDecimal tareWeightOz;
    public BigDecimal maxWeightOz;
    public Boolean enabled;
}
