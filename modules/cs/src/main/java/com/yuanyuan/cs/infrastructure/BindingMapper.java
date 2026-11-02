package com.yuanyuan.cs.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** cs_external_binding：外部会话与工单绑定（主键 provider + external_ticket_id）。 */
@Mapper
public interface BindingMapper {

    @Insert("INSERT IGNORE INTO cs_external_binding (provider, external_ticket_id, case_no, created_at)"
            + " VALUES (#{provider}, #{ticketId}, #{caseNo}, #{now})")
    int insertIgnore(
            @Param("provider") String provider,
            @Param("ticketId") String ticketId,
            @Param("caseNo") String caseNo,
            @Param("now") LocalDateTime now);

    @Select("SELECT case_no FROM cs_external_binding WHERE provider = #{provider} AND external_ticket_id = #{ticketId}")
    String caseOf(@Param("provider") String provider, @Param("ticketId") String ticketId);

    @Select("SELECT CONCAT(provider, ':', external_ticket_id) FROM cs_external_binding WHERE case_no = #{caseNo}"
            + " ORDER BY created_at")
    List<String> bindingsOf(@Param("caseNo") String caseNo);
}
