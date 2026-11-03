package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.LocalDateTime;

@TableName("freight_template")
public class FreightTemplateRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long sellerId;
    public DeliveryBy deliveryBy;
    public String name;
    public String chargeMode;
    public Boolean isDefault;
    public String status;
    public Integer version;
    public Long operatorId;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
