package com.yuanyuan.config.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** ext_definition 表行。 */
@TableName("ext_definition")
public class ExtDefinitionRow {
    @TableId(type = IdType.INPUT)
    public String code;

    public String ownerType;
    public Long ownerId;
    public String kind;
    public String valueType;
    public String enumValues;
    public String targets;
    public String writableBy;
    public Integer buyerVisible;
    public Integer sellerVisible;
    public String propagate;
    public String capabilities;
    public String audienceTag;
    public Integer requiredOnPurchase;
    public Integer maxLength;
    public String status;
    public Integer version;
    public String pendingCapabilities;
    public Long pendingBy;
    public LocalDateTime effectiveFrom;
    public LocalDateTime effectiveTo;
    public Long createdBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
