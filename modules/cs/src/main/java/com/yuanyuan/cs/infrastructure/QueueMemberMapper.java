package com.yuanyuan.cs.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** cs_queue_member：自动分派的队列成员。 */
@Mapper
public interface QueueMemberMapper {

    /** 成员行与其未结工单数。 */
    class MemberRow {
        public String queueCode;
        public Long staffId;
        public LocalDateTime lastAssignedAt;
        public String skills;
        public Long openCases;
    }

    @Select("SELECT m.queue_code, m.staff_id, m.last_assigned_at, m.skills,"
            + " (SELECT COUNT(*) FROM cs_case c WHERE c.assignee_id = m.staff_id"
            + "   AND c.status IN ('NEW', 'ASSIGNED', 'WAIT_SELLER', 'WAIT_INTERNAL', 'WAIT_REQUESTER', 'REOPENED')) AS open_cases"
            + " FROM cs_queue_member m WHERE m.queue_code = #{queue} ORDER BY m.staff_id")
    List<MemberRow> list(@Param("queue") String queueCode);

    @Delete("DELETE FROM cs_queue_member WHERE queue_code = #{queue}")
    int clear(@Param("queue") String queueCode);

    @Insert("INSERT INTO cs_queue_member (queue_code, staff_id, last_assigned_at, skills, created_by, created_at)"
            + " VALUES (#{queue}, #{staff}, #{last}, #{skills}, #{by}, #{now})")
    int add(
            @Param("queue") String queueCode,
            @Param("staff") long staffId,
            @Param("last") LocalDateTime lastAssignedAt,
            @Param("skills") String skills,
            @Param("by") long operatorId,
            @Param("now") LocalDateTime now);

    @Update("UPDATE cs_queue_member SET skills = #{skills} WHERE queue_code = #{queue} AND staff_id = #{staff}")
    int setSkills(@Param("queue") String queueCode, @Param("staff") long staffId, @Param("skills") String skills);

    @Update("UPDATE cs_queue_member SET last_assigned_at = #{now} WHERE queue_code = #{queue} AND staff_id = #{staff}")
    int touch(@Param("queue") String queueCode, @Param("staff") long staffId, @Param("now") LocalDateTime now);
}
