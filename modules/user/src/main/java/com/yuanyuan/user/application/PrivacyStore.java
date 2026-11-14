package com.yuanyuan.user.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.user.api.PrivacyAdminApi;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 隐私派发的持久化（privacy_task、data_inventory、legal_hold；V202612222304）。只被本模块隐私服务使用；
 * 任务状态只从非终态迁出（条件更新），重复回执不改写终态。
 */
@Component
class PrivacyStore {

    /**
     * 执行处理器的模块（账号级个人信息所在的模块；其余按法定保留登记）。payment：已保存的支付方式与渠道客户
     * （一期收尾切片 F，变更 iteration-4 #398；支付单等仍按法定保留，由支付处理器在回执中注明）。
     * product：评价（迭代 5 切片 5B，变更 iteration-5 #46：评价匿名化、图片与历史版本删除）。
     * trade：购物车（变更 iteration-5 #330；订单记录仍按法定保留，由处理器在回执中注明）。
     */
    static final List<String> HANDLER_MODULES =
            List.of("user", "notification", "cs", "payment", "product", "fulfillment", "trade");

    static final String RETAINED = "RETAINED";

    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final Clock clock;

    PrivacyStore(JdbcClient jdbc, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
    }

    record TaskRow(
            String requestNo,
            String module,
            String action,
            String status,
            String retainedReason,
            String handlerNote,
            String result,
            int attempts,
            String lastError,
            LocalDateTime updatedAt) {}

    record InventoryRow(
            String module,
            String tableName,
            String fieldName,
            String category,
            boolean sensitive,
            String retention,
            String deletionMethod,
            boolean legalHoldApplicable,
            String handler,
            String retainedReason) {}

    record HoldRow(
            String holdNo,
            String scopeType,
            String scopeId,
            String reason,
            long createdBy,
            LocalDateTime createdAt,
            Long releasedBy,
            LocalDateTime releasedAt,
            String releaseReason) {}

    // ---------------------------------------------------------------- 任务

    /** INSERT IGNORE（同一请求同一模块同一动作只登记一次）。 */
    void insertTask(String requestNo, String module, TaskAction action, TaskStatus status, String retainedReason) {
        LocalDateTime now = now();
        jdbc.sql("""
                        INSERT IGNORE INTO privacy_task (id, request_no, module, action, status, retained_reason, attempts,
                          version, created_at, updated_at)
                        VALUES (:id, :no, :module, :action, :status, :reason, 0, 0, :now, :now)""")
                .param("id", ids.nextId())
                .param("no", requestNo)
                .param("module", module)
                .param("action", action.name())
                .param("status", status.name())
                .param("reason", truncate(retainedReason, 255))
                .param("now", now)
                .update();
    }

    List<TaskRow> tasks(String requestNo) {
        return jdbc.sql("""
                        SELECT request_no, module, action, status, retained_reason, handler_note, CAST(result AS CHAR) AS result, attempts,
                               last_error, updated_at
                          FROM privacy_task WHERE request_no = :no ORDER BY module, action""").param("no", requestNo).query(TaskRow.class).list();
    }

    /**
     * 运营人工标记：只从 PENDING / FAILED 迁出；备注写 handler_note（内部可见），不动 retained_reason（会进入给买家的完成通知），
     * 失败时备注同时作为错误（变更 iteration-5 #770）。返回影响行数。
     */
    int mark(String requestNo, String module, String action, String status, String note) {
        return jdbc.sql("""
                        UPDATE privacy_task
                           SET status = :status, handler_note = :note,
                               attempts = attempts + CASE WHEN :status = 'FAILED' THEN 1 ELSE 0 END,
                               last_error = :error, version = version + 1, updated_at = :now
                         WHERE request_no = :no AND module = :module AND action = :action
                           AND status IN ('PENDING', 'FAILED')""")
                .param("status", status)
                .param("note", truncate(note, 255))
                .param("error", "FAILED".equals(status) ? truncate(note, 512) : null)
                .param("now", now())
                .param("no", requestNo)
                .param("module", module)
                .param("action", action)
                .update();
    }

    /** 回执：只从 PENDING / FAILED 迁出；FAILED 累加尝试次数。返回影响行数。 */
    int report(
            String requestNo,
            String module,
            String action,
            String status,
            String retainedReason,
            Integer affectedRows,
            String error) {
        return jdbc.sql("""
                        UPDATE privacy_task
                           SET status = :status, retained_reason = COALESCE(:reason, retained_reason),
                               result = CASE WHEN :rows IS NULL THEN result ELSE JSON_OBJECT('affectedRows', :rows) END,
                               attempts = attempts + CASE WHEN :status = 'FAILED' THEN 1 ELSE 0 END,
                               last_error = :error, version = version + 1, updated_at = :now
                         WHERE request_no = :no AND module = :module AND action = :action
                           AND status IN ('PENDING', 'FAILED')""")
                .param("status", status)
                .param("reason", truncate(retainedReason, 255))
                .param("rows", affectedRows)
                .param("error", truncate(error, 512))
                .param("now", now())
                .param("no", requestNo)
                .param("module", module)
                .param("action", action)
                .update();
    }

    /**
     * 全部任务结清。锁定读（FOR SHARE）读最新已提交的任务状态：多个模块的回执在各自事务里并发提交时，普通快照读看不到对方
     * 刚提交的回执，会导致谁都不去完成请求；调用方先 {@link #lockRequest} 串行化同一请求的回执。
     */
    boolean allSettled(String requestNo) {
        Integer open = jdbc.sql("""
                        SELECT COUNT(*) FROM privacy_task WHERE request_no = :no AND status IN ('PENDING', 'FAILED')
                           FOR SHARE""").param("no", requestNo).query(Integer.class).single();
        return open == 0;
    }

    /** 锁定请求行（同一请求的回执、完成、驳回串行化）。 */
    void lockRequest(String requestNo) {
        jdbc.sql("SELECT id FROM privacy_request WHERE request_no = :no FOR UPDATE")
                .param("no", requestNo)
                .query(Long.class)
                .optional();
    }

    /** 失败或仍待处理的模块（重新派发用）。 */
    List<String> openModules(String requestNo) {
        return jdbc.sql("""
                        SELECT DISTINCT module FROM privacy_task WHERE request_no = :no AND status IN ('PENDING', 'FAILED')
                         ORDER BY module""").param("no", requestNo).query(String.class).list();
    }

    // ---------------------------------------------------------------- 数据清单

    List<InventoryRow> inventory() {
        return jdbc.sql("""
                        SELECT module, table_name, field_name, category, is_sensitive = 1 AS `sensitive`, retention, deletion_method,
                               legal_hold_applicable = 1 AS legal_hold_applicable, handler, retained_reason
                          FROM data_inventory ORDER BY module, id""").query(InventoryRow.class).list();
    }

    // ---------------------------------------------------------------- 法律保留

    boolean isHeld(String scopeType, String scopeId) {
        Integer n = jdbc.sql("""
                        SELECT COUNT(*) FROM legal_hold WHERE scope_type = :t AND scope_id = :id AND released_at IS NULL""")
                .param("t", scopeType)
                .param("id", scopeId)
                .query(Integer.class)
                .single();
        return n > 0;
    }

    String insertHold(String scopeType, String scopeId, String reason, long operatorId) {
        long id = ids.nextId();
        String no = "LH" + id;
        jdbc.sql("""
                        INSERT INTO legal_hold (id, hold_no, scope_type, scope_id, reason, created_by, created_at, version)
                        VALUES (:id, :no, :t, :sid, :reason, :op, :now, 0)""")
                .param("id", id)
                .param("no", no)
                .param("t", scopeType)
                .param("sid", scopeId)
                .param("reason", truncate(reason, 255))
                .param("op", operatorId)
                .param("now", now())
                .update();
        return no;
    }

    int releaseHold(String holdNo, String reason, long operatorId) {
        return jdbc.sql("""
                        UPDATE legal_hold SET released_by = :op, released_at = :now, release_reason = :reason,
                               version = version + 1
                         WHERE hold_no = :no AND released_at IS NULL""")
                .param("op", operatorId)
                .param("now", now())
                .param("reason", truncate(reason, 255))
                .param("no", holdNo)
                .update();
    }

    HoldRow hold(String holdNo) {
        return jdbc.sql("""
                        SELECT hold_no, scope_type, scope_id, reason, created_by, created_at, released_by, released_at,
                               release_reason FROM legal_hold WHERE hold_no = :no""").param("no", holdNo).query(HoldRow.class).optional().orElse(null);
    }

    List<HoldRow> holds(boolean activeOnly) {
        return jdbc.sql(
                        "SELECT hold_no, scope_type, scope_id, reason, created_by, created_at, released_by, released_at,"
                                + " release_reason FROM legal_hold"
                                + (activeOnly ? " WHERE released_at IS NULL" : "")
                                + " ORDER BY created_at DESC LIMIT 200")
                .query(HoldRow.class)
                .list();
    }

    static PrivacyAdminApi.LegalHoldView view(HoldRow h) {
        return new PrivacyAdminApi.LegalHoldView(
                h.holdNo(),
                h.scopeType(),
                h.scopeId(),
                h.reason(),
                h.createdBy(),
                instant(h.createdAt()),
                h.releasedBy(),
                instant(h.releasedAt()),
                h.releaseReason());
    }

    static java.time.Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
