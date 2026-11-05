package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface OrderTagMapper extends BaseMapper<OrderTagRow> {

    /** 同一实体同一 code 后写覆盖前写，已撤销的重新生效。 */
    @Insert(
            "INSERT INTO order_tag (id, entity_type, entity_no, tag_code, value, source, source_ref, status, created_by, created_at, updated_at)"
                    + " VALUES (#{r.id}, #{r.entityType}, #{r.entityNo}, #{r.tagCode}, #{r.value}, #{r.source}, #{r.sourceRef}, 'ACTIVE',"
                    + " #{r.createdBy}, #{r.createdAt}, #{r.updatedAt})"
                    + " ON DUPLICATE KEY UPDATE value = VALUES(value), source = VALUES(source), source_ref = VALUES(source_ref),"
                    + " status = 'ACTIVE', revoked_by = NULL, revoked_at = NULL, created_by = VALUES(created_by), updated_at = VALUES(updated_at)")
    int upsert(@Param("r") OrderTagRow row);
}
