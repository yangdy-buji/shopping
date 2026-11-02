package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CaseEventMapper extends BaseMapper<CaseEventRow> {

    /** 带 requestId 的记录按 (case_no, request_id) 去重：返回 0 表示重复请求。 */
    @Insert(
            "INSERT IGNORE INTO cs_case_event (id, case_no, request_id, event_type, from_status, to_status, actor_type, actor_id,"
                    + " content, conversation_ref, visible_to, created_at) VALUES (#{r.id}, #{r.caseNo}, #{r.requestId}, #{r.eventType},"
                    + " #{r.fromStatus}, #{r.toStatus}, #{r.actorType}, #{r.actorId}, #{r.content}, #{r.conversationRef}, #{r.visibleTo},"
                    + " #{r.createdAt})")
    int insertIgnore(@Param("r") CaseEventRow row);

    @Select("SELECT * FROM cs_case_event WHERE case_no = #{no} ORDER BY created_at, id")
    List<CaseEventRow> timeline(@Param("no") String caseNo);

    @Select("SELECT COUNT(*) FROM cs_case_event WHERE case_no = #{no} AND request_id = #{rid}")
    int countRequest(@Param("no") String caseNo, @Param("rid") String requestId);
}
