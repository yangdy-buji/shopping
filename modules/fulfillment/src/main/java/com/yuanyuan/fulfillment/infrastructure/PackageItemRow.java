package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;

/** package_item 行（public 字段，列名下划线自动映射）。 */
@TableName("package_item")
public class PackageItemRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String packageNo;
    public Long itemId;
    public BigDecimal quantity;
}
