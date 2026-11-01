package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 category（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("category")
public class CategoryRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long parentId;
    public Integer level;
    public String path;
    public String name;
    public Boolean isLeaf;
    public Integer sort;
    public String status;
    public String taxCode;
    public String defaultReturnPolicy;
    public Integer defaultHandlingDays;
    public String complianceFlags;
    public String shipRestriction;
    public String restrictedType;
    public Boolean deleted;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
