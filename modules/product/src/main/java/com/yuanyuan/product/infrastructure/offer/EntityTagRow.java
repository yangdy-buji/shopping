package com.yuanyuan.product.infrastructure.offer;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** entity_tag 表行（商品侧实例标签的事实来源）。 */
@TableName("entity_tag")
public class EntityTagRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String entityType;
    public Long entityId;
    public String tagCode;
    public String value;
    public String source;
    public String sourceRef;
    public LocalDateTime effectiveFrom;
    public LocalDateTime expireAt;
    public Long createdBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
