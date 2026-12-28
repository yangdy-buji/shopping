package com.yuanyuan.notification.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface EventTemplateMappingMapper {

    /** 后台列表一行。 */
    class MappingRow {
        public Long id;
        public String eventType;
        public String recipientRole;
        public String templateCode;
        public String channels;
        public String conditionExpr;
        public String filterExpr;
        public Boolean enabled;
        public Integer version;
        public LocalDateTime updatedAt;
    }

    /** 启用且渠道含 EMAIL 的映射：事件 + 收件角色 → 模板编码（邮件监听器用；后台取消 EMAIL 渠道即不再发邮件，变更 iteration-5 #247）。 */
    @Select("SELECT template_code FROM event_template_mapping WHERE event_type = #{event} AND recipient_role = #{role}"
            + " AND enabled = 1 AND JSON_CONTAINS(channels, '\"EMAIL\"')")
    List<String> templates(@Param("event") String eventType, @Param("role") String recipientRole);

    /** 映射启用且渠道含 INBOX（站内信，变更 iteration-4 #312）。 */
    @Select("SELECT COUNT(*) FROM event_template_mapping WHERE event_type = #{event} AND recipient_role = #{role}"
            + " AND template_code = #{template} AND enabled = 1 AND JSON_CONTAINS(channels, '\"INBOX\"')")
    int inboxEnabled(
            @Param("event") String eventType, @Param("role") String recipientRole, @Param("template") String template);

    /** 映射启用且渠道含 SMS（自提逾期短信，cn-#144）。 */
    @Select("SELECT COUNT(*) FROM event_template_mapping WHERE event_type = #{event} AND recipient_role = #{role}"
            + " AND template_code = #{template} AND enabled = 1 AND JSON_CONTAINS(channels, '\"SMS\"')")
    int smsEnabled(
            @Param("event") String eventType, @Param("role") String recipientRole, @Param("template") String template);

    /** 模板的启用映射上的条件（发送前过滤，变更 iteration-5 #528）。 */
    @Select("SELECT filter_expr FROM event_template_mapping WHERE template_code = #{template} AND enabled = 1")
    List<String> conditions(@Param("template") String templateCode);

    /** 改条件（只有不是合规必发的映射可以有条件）。 */
    @Update("UPDATE event_template_mapping SET filter_expr = #{expr} WHERE id = #{id}")
    int updateCondition(@Param("id") long id, @Param("expr") String expr);

    @Select(
            "SELECT id, event_type, recipient_role, template_code, CAST(channels AS CHAR) AS channels, condition_expr, filter_expr,"
                    + " enabled, version, updated_at FROM event_template_mapping ORDER BY event_type, recipient_role, template_code")
    List<MappingRow> listAll();

    @Select(
            "SELECT id, event_type, recipient_role, template_code, CAST(channels AS CHAR) AS channels, condition_expr, filter_expr,"
                    + " enabled, version, updated_at FROM event_template_mapping WHERE id = #{id}")
    MappingRow find(@Param("id") long id);

    @Update("UPDATE event_template_mapping SET enabled = #{enabled}, channels = CAST(#{channels} AS JSON),"
            + " version = version + 1, updated_by = #{operator}, updated_at = #{now}"
            + " WHERE id = #{id} AND version = #{expected}")
    int updateIfVersion(
            @Param("id") long id,
            @Param("enabled") boolean enabled,
            @Param("channels") String channelsJson,
            @Param("expected") int expectedVersion,
            @Param("operator") long operatorId,
            @Param("now") LocalDateTime now);
}
