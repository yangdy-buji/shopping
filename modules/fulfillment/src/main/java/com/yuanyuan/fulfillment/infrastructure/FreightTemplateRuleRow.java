package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;

@TableName("freight_template_rule")
public class FreightTemplateRuleRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long templateId;
    public String serviceLevel;
    public String regionType;
    /** JSON 数组，可空 */
    public String regionCodes;

    public Boolean undeliverable;
    public BigDecimal firstUnit;
    public BigDecimal firstFee;
    public BigDecimal additionalUnit;
    public BigDecimal additionalFee;
    public String currency;
    public Integer priority;
}
