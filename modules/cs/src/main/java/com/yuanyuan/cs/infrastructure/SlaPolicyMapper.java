package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SlaPolicyMapper extends BaseMapper<SlaPolicyRow> {

    /** 渠道精确匹配优先于 *。 */
    @Select(
            "SELECT * FROM sla_policy WHERE queue_code = #{queue} AND priority = #{priority} AND channel IN (#{channel}, '*')"
                    + " AND status = 'ACTIVE' ORDER BY channel = '*'")
    List<SlaPolicyRow> match(
            @Param("queue") String queueCode, @Param("priority") String priority, @Param("channel") String channel);

    @Select("SELECT * FROM sla_policy WHERE status = 'ACTIVE' ORDER BY queue_code, priority, channel")
    List<SlaPolicyRow> listActive();

    @Insert("INSERT INTO sla_policy (id, queue_code, priority, channel, first_response_minutes, resolve_minutes,"
            + " business_hours_only, escalation, status, updated_at) VALUES (#{r.id}, #{r.queueCode}, #{r.priority}, #{r.channel},"
            + " #{r.firstResponseMinutes}, #{r.resolveMinutes}, #{r.businessHoursOnly}, #{r.escalation}, 'ACTIVE', #{r.updatedAt})"
            + " ON DUPLICATE KEY UPDATE first_response_minutes = VALUES(first_response_minutes),"
            + " resolve_minutes = VALUES(resolve_minutes), business_hours_only = VALUES(business_hours_only),"
            + " escalation = VALUES(escalation), status = 'ACTIVE', updated_at = VALUES(updated_at)")
    int upsert(@Param("r") SlaPolicyRow row);
}
