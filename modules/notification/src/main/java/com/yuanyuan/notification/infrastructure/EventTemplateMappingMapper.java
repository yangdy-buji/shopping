package com.yuanyuan.notification.infrastructure;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface EventTemplateMappingMapper {

    /** 启用的映射：事件 + 收件角色 → 模板编码（渠道一期只有 EMAIL）。 */
    @Select(
            "SELECT template_code FROM event_template_mapping WHERE event_type = #{event} AND recipient_role = #{role} AND enabled = 1")
    List<String> templates(@Param("event") String eventType, @Param("role") String recipientRole);

    /** 映射启用且渠道含 INBOX（站内信，变更 iteration-4 #312）。 */
    @Select("SELECT COUNT(*) FROM event_template_mapping WHERE event_type = #{event} AND recipient_role = #{role}"
            + " AND template_code = #{template} AND enabled = 1 AND JSON_CONTAINS(channels, '\"INBOX\"')")
    int inboxEnabled(
            @Param("event") String eventType, @Param("role") String recipientRole, @Param("template") String template);
}
