package com.yuanyuan.user.application;

import com.yuanyuan.user.api.AuditApi;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 切换时间与审计：导入记录、清空本地 TOTP 读取。 */
@Component
@Profile("staff-import")
class StaffImportState {

    /** 切换时间在 staff_reconcile_state 里的键。 */
    static final String CUTOVER_JOB = "user.staff-import.cutover";

    /** 回滚窗口：切换后 30 天内不得清空本地 TOTP（Global Constraints）。 */
    static final Duration ROLLBACK_WINDOW = Duration.ofDays(30);

    /** 审计动作：正式导入（每次成功返回一条汇总）与清空本地 TOTP；操作者为 SYSTEM / 0，目标 ADMIN_ACCOUNT / all。 */
    static final String IMPORT_ACTION = "system:account:import";

    static final String MFA_CLEAR_ACTION = "system:account:mfa-clear";

    private final JdbcClient jdbc;
    private final AuditApi audit;

    StaffImportState(JdbcClient jdbc, AuditApi audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    void audit(String action, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "SYSTEM", 0, 1L, action, "ADMIN_ACCOUNT", "all", detail, null, null));
    }

    void recordCutover(Instant at) {
        jdbc.sql("""
                        INSERT INTO staff_reconcile_state (job, last_success_at, updated_at)
                        VALUES (:job, :at, UTC_TIMESTAMP(3))
                        ON DUPLICATE KEY UPDATE last_success_at = VALUES(last_success_at), updated_at = VALUES(updated_at)""")
                .param("job", CUTOVER_JOB)
                .param("at", LocalDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }

    Instant cutoverTime() {
        return jdbc.sql("SELECT last_success_at FROM staff_reconcile_state WHERE job = :job")
                .param("job", CUTOVER_JOB)
                .query(LocalDateTime.class)
                .optional()
                .map(t -> t.toInstant(ZoneOffset.UTC))
                .orElse(null);
    }
}
