package com.yuanyuan.product.infrastructure.offer;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** tag_rule 表行（规则打标）。 */
@TableName("tag_rule")
public class TagRuleRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String tagCode;
    public String value;
    public String conditionJson;
    public Boolean enabled;
    public Integer version;
    public Long createdBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
