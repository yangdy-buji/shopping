package com.yuanyuan.product.infrastructure.offer;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface EntityTagMapper extends BaseMapper<EntityTagRow> {

    /** 同一实体同一 code 后写覆盖前写（uk_entity_tag）。 */
    @Insert(
            "INSERT INTO entity_tag (id, entity_type, entity_id, tag_code, value, source, source_ref, effective_from, expire_at,"
                    + " created_by, created_at, updated_at) VALUES (#{r.id}, #{r.entityType}, #{r.entityId}, #{r.tagCode}, #{r.value},"
                    + " #{r.source}, #{r.sourceRef}, #{r.effectiveFrom}, #{r.expireAt}, #{r.createdBy}, #{r.createdAt}, #{r.updatedAt})"
                    + " ON DUPLICATE KEY UPDATE value = VALUES(value), source = VALUES(source), source_ref = VALUES(source_ref),"
                    + " expire_at = VALUES(expire_at), created_by = VALUES(created_by), updated_at = VALUES(updated_at)")
    int upsert(@Param("r") EntityTagRow row);
}
