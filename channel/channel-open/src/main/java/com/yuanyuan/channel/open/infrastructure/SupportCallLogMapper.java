package com.yuanyuan.channel.open.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 出站调用记录（字段不含个人信息）。 */
@Mapper
public interface SupportCallLogMapper {

    @Insert("INSERT INTO support_tool_call_log (id, provider, operation, ticket_id, fields, result, created_at)"
            + " VALUES (#{id}, #{provider}, #{operation}, #{ticketId}, #{fields}, #{result}, #{now})")
    int insert(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("operation") String operation,
            @Param("ticketId") String ticketId,
            @Param("fields") String fieldsJson,
            @Param("result") String result,
            @Param("now") LocalDateTime now);

    @Select("SELECT operation, ticket_id AS ticketId, fields, result FROM support_tool_call_log"
            + " WHERE provider = #{provider} AND ticket_id = #{ticketId} ORDER BY created_at, id")
    List<Map<String, Object>> byTicket(@Param("provider") String provider, @Param("ticketId") String ticketId);
}
