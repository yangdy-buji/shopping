package com.yuanyuan.cs.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** cs_agent_presence：坐席在线状态。在线读时判定，不需要清理任务。 */
@Mapper
public interface AgentPresenceMapper {

    /** 心跳：第一次视为上线；已选择离开或离线的状态不被心跳改回。 */
    @Insert("INSERT INTO cs_agent_presence (staff_id, status, last_heartbeat_at, updated_at)"
            + " VALUES (#{staff}, 'ONLINE', #{now}, #{now})"
            + " ON DUPLICATE KEY UPDATE last_heartbeat_at = VALUES(last_heartbeat_at), updated_at = VALUES(updated_at)")
    int heartbeat(@Param("staff") long staffId, @Param("now") LocalDateTime now);

    @Insert("INSERT INTO cs_agent_presence (staff_id, status, last_heartbeat_at, updated_at)"
            + " VALUES (#{staff}, #{status}, #{now}, #{now})"
            + " ON DUPLICATE KEY UPDATE status = VALUES(status), last_heartbeat_at = VALUES(last_heartbeat_at),"
            + " updated_at = VALUES(updated_at)")
    int setStatus(@Param("staff") long staffId, @Param("status") String status, @Param("now") LocalDateTime now);

    @Select("SELECT status FROM cs_agent_presence WHERE staff_id = #{staff}")
    String status(@Param("staff") long staffId);

    @Select("SELECT staff_id FROM cs_agent_presence WHERE status = 'ONLINE' AND last_heartbeat_at >= #{after}")
    List<Long> onlineSince(@Param("after") LocalDateTime after);
}
