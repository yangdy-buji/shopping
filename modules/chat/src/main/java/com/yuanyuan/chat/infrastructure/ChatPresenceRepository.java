package com.yuanyuan.chat.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** chat_agent_presence 与 chat_setting 的读写。 */
@Repository
public class ChatPresenceRepository {

    private static final String SELECT =
            "SELECT p.agent_id, p.status, p.heartbeat_at, (SELECT COUNT(*) FROM chat_session s"
                    + " WHERE s.agent_id = p.agent_id AND s.status = 'HUMAN_ACTIVE') AS serving FROM chat_agent_presence p";

    private final JdbcClient jdbc;

    public ChatPresenceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record PresenceRow(long agentId, String status, LocalDateTime heartbeatAt, int serving) {}

    public record SettingRow(String businessHours, int version) {}

    public Optional<PresenceRow> find(long agentId) {
        return jdbc.sql(SELECT + " WHERE p.agent_id = ?")
                .param(agentId)
                .query(PresenceRow.class)
                .optional();
    }

    /** 同一坐席的接起串行，接待数才不会超。 */
    public void lock(long agentId) {
        jdbc.sql("SELECT agent_id FROM chat_agent_presence WHERE agent_id = ? FOR UPDATE")
                .param(agentId)
                .query(Long.class)
                .optional();
    }

    public List<PresenceRow> active(LocalDateTime aliveAfter) {
        return jdbc.sql(SELECT + " WHERE p.status IN ('ONLINE', 'AWAY') AND p.heartbeat_at > ? ORDER BY p.agent_id")
                .param(aliveAfter)
                .query(PresenceRow.class)
                .list();
    }

    public boolean anyOnline(LocalDateTime aliveAfter) {
        return jdbc.sql("SELECT COUNT(*) FROM chat_agent_presence WHERE status = 'ONLINE' AND heartbeat_at > ?")
                        .param(aliveAfter)
                        .query(Long.class)
                        .single()
                > 0;
    }

    public void setStatus(long agentId, String status, LocalDateTime now) {
        jdbc.sql("INSERT INTO chat_agent_presence (agent_id, status, heartbeat_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?) AS n ON DUPLICATE KEY UPDATE status = n.status,"
                        + " heartbeat_at = n.heartbeat_at, updated_at = n.updated_at")
                .params(agentId, status, now, now, now)
                .update();
    }

    public void heartbeat(long agentId, LocalDateTime now) {
        jdbc.sql("UPDATE chat_agent_presence SET heartbeat_at = ?, updated_at = ? WHERE agent_id = ?")
                .params(now, now, agentId)
                .update();
    }

    /** 只往前拨，不会把已经更早的心跳拨晚。 */
    public void expire(long agentId, LocalDateTime heartbeatAt, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE chat_agent_presence SET heartbeat_at = LEAST(heartbeat_at, ?), updated_at = ? WHERE agent_id = ?")
                .params(heartbeatAt, now, agentId)
                .update();
    }

    public SettingRow setting() {
        return jdbc.sql("SELECT business_hours, version FROM chat_setting WHERE id = 1")
                .query(SettingRow.class)
                .single();
    }

    public int saveSetting(String businessHours, int version, long operatorId, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE chat_setting SET business_hours = ?, version = version + 1, updated_by = ?, updated_at = ?"
                                + " WHERE id = 1 AND version = ?")
                .params(businessHours, operatorId, now, version)
                .update();
    }
}
