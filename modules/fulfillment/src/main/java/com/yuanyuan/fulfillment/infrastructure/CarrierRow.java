package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** carrier 行（public 字段，列名下划线自动映射）。 */
@TableName("carrier")
public class CarrierRow {
    @TableId(type = IdType.INPUT)
    public String carrierCode;

    public String name;
    /** 适用站点国家（中国站 C3-3c，cn-#35）；为空各站通用（OTHER）。 */
    public String country;
    /** 买家自寄退货下拉顺序（小在前，空排最后；cn-#35）。 */
    public Integer sortOrder;

    public String trackingRegex;
    public String trackingUrlTemplate;
    public Boolean sellerSelectable;
    public Boolean enabled;
    public LocalDateTime updatedAt;
}
