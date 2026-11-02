package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** ship_from_address 行（public 字段，列名下划线自动映射）。 */
@TableName("ship_from_address")
public class ShipFromAddressRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long warehouseId;
    public String name;
    public String company;
    public String street1;
    public String street2;
    public String city;
    public String state;
    public String zip;
    public String phone;
    public LocalDateTime updatedAt;
}
