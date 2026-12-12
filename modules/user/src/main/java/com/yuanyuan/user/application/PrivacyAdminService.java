package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyAdminApi;
import com.yuanyuan.user.api.PrivacyRequestApi;
import com.yuanyuan.user.api.PrivacyRequestStatus;
import com.yuanyuan.user.api.PrivacyRequestType;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.PrivacyRules;
import com.yuanyuan.user.infrastructure.PrivacyRequestMapper;
import com.yuanyuan.user.infrastructure.PrivacyRequestRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理后台“隐私与同意”（管理后台 #14，privacy:handle；一期收尾 A1，设计变更 iteration-4 #305–#309）：请求工单、各模块执行进度、
 * 延期 / 驳回 / 人工完成 / 重新派发、法律保留、同意记录与个人数据清单。写操作与审计（privacy:*）同一事务。
 */
@Service
class PrivacyAdminService implements PrivacyAdminApi {

    private static final Set<String> SCOPES =
            Set.of(LegalHoldApi.SCOPE_USER, LegalHoldApi.SCOPE_ORDER, LegalHoldApi.SCOPE_CASE);

    private final PrivacyRequestMapper requests;
    private final PrivacyStore store;
    private final PrivacyTaskService tasks;
    private final PrivacyDispatcher dispatcher;
    private final PrivacyMails mails;
    private final UserMapper users;
    private final AuditApi audit;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final PrivacyRequestService submitter;

    PrivacyAdminService(
            PrivacyRequestMapper requests,
            PrivacyStore store,
            PrivacyTaskService tasks,
            PrivacyDispatcher dispatcher,
            PrivacyMails mails,
            UserMapper users,
            AuditApi audit,
            JdbcClient jdbc,
            Clock clock,
            PrivacyRequestService submitter) {
        this.submitter = submitter;
        this.requests = requests;
        this.store = store;
        this.tasks = tasks;
        this.dispatcher = dispatcher;
        this.mails = mails;
        this.users = users;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 查询

    @Override
    public PageResult<PrivacyRequestRow> list(PrivacyRequestQuery q, PageQuery page) {
        PageQuery p = page == null ? new PageQuery(1, 20) : page;
        QueryWrapper<com.yuanyuan.user.infrastructure.PrivacyRequestRow> w = new QueryWrapper<>();
        if (q != null) {
            w.eq(
                    q.status() != null,
                    "status",
                    q.status() == null ? null : q.status().name());
            w.eq(q.type() != null, "`type`", q.type() == null ? null : q.type().name());
            w.eq(q.requestNo() != null && !q.requestNo().isBlank(), "request_no", q.requestNo());
            if (q.dueWithinDays() != null) {
                LocalDateTime limit = ldt(clock.instant().plus(Duration.ofDays(Math.max(0, q.dueWithinDays()))));
                w.in("status", PrivacyRequestStatus.RECEIVED.name(), PrivacyRequestStatus.IN_PROGRESS.name())
                        .apply("COALESCE(extended_due_at, due_at) <= {0}", limit);
            }
        }
        long total = requests.selectCount(w);
        w.last("ORDER BY status IN ('COMPLETED', 'REJECTED'), COALESCE(extended_due_at, due_at) LIMIT " + p.size()
                + " OFFSET " + ((long) (p.page() - 1) * p.size()));
        List<com.yuanyuan.user.infrastructure.PrivacyRequestRow> rows = total == 0 ? List.of() : requests.selectList(w);
        return new PageResult<>(rows.stream().map(this::row).toList(), total, p.page(), p.size());
    }

    @Override
    public PrivacyRequestDetail detail(String requestNo) {
        com.yuanyuan.user.infrastructure.PrivacyRequestRow r = require(requestNo);
        boolean held =
                r.subjectUserId != null && store.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(r.subjectUserId));
        List<TaskView> taskViews = store.tasks(requestNo).stream()
                .map(t -> new TaskView(
                        t.module(),
                        t.action(),
                        t.status(),
                        t.retainedReason(),
                        t.handlerNote(),
                        affected(t.result()),
                        t.attempts(),
                        t.lastError(),
                        PrivacyStore.instant(t.updatedAt())))
                .toList();
        return new PrivacyRequestDetail(
                row(r), r.extensionReason, r.rejectReason, r.completionNote, r.handlerId, held, taskViews);
    }

    // ---------------------------------------------------------------- 处理

    @Override
    @Transactional
    public PrivacyRequestDetail extend(String requestNo, int days, String reason, long operatorId) {
        String why = requireText(reason, "reasonRequired");
        if (!PrivacyRules.validExtension(days)) {
            throw invalid("extensionDays");
        }
        com.yuanyuan.user.infrastructure.PrivacyRequestRow r = requireOpen(requestNo);
        if (r.extendedDueAt != null) {
            throw new BizException(UserError.PRIVACY_ALREADY_EXTENDED);
        }
        LocalDateTime newDue = r.dueAt.plusDays(days);
        int n = requests.update(
                null,
                new UpdateWrapper<com.yuanyuan.user.infrastructure.PrivacyRequestRow>()
                        .set("extended_due_at", newDue)
                        .set("extension_reason", PrivacyStore.truncate(why, 255))
                        .set("handler_id", operatorId)
                        .set("due_reminded_at", null)
                        .set("updated_at", store.now())
                        .setSql("version = version + 1")
                        .eq("request_no", requestNo)
                        .isNull("extended_due_at")
                        .eq("version", r.version));
        if (n == 0) {
            throw new BizException(UserError.PRIVACY_ALREADY_EXTENDED);
        }
        audit(operatorId, "privacy:request:extend", requestNo, Map.of("days", days), why);
        r.extensionReason = why;
        notifyBuyer(r, u -> mails.extended(r, u.id, u.email, newDue.toInstant(ZoneOffset.UTC)));
        return detail(requestNo);
    }

    @Override
    @Transactional
    public PrivacyRequestDetail complete(String requestNo, String note, long operatorId) {
        requireOpen(requestNo);
        if (!store.allSettled(requestNo)) {
            throw new BizException(UserError.PRIVACY_TASKS_PENDING);
        }
        tasks.completeIfSettled(requestNo, note, operatorId);
        audit(operatorId, "privacy:request:complete", requestNo, Map.of(), note);
        return detail(requestNo);
    }

    @Override
    @Transactional
    public PrivacyRequestDetail reject(String requestNo, String reason, long operatorId) {
        String why = requireText(reason, "reasonRequired");
        com.yuanyuan.user.infrastructure.PrivacyRequestRow r = requireOpen(requestNo);
        LocalDateTime now = store.now();
        int n = requests.update(
                null,
                new UpdateWrapper<com.yuanyuan.user.infrastructure.PrivacyRequestRow>()
                        .set("status", PrivacyRequestStatus.REJECTED.name())
                        .set("reject_reason", PrivacyStore.truncate(why, 255))
                        .set("completed_at", now)
                        .set("handler_id", operatorId)
                        .set("updated_at", now)
                        .setSql("version = version + 1")
                        .eq("request_no", requestNo)
                        .in("status", PrivacyRequestStatus.RECEIVED.name(), PrivacyRequestStatus.IN_PROGRESS.name()));
        if (n == 0) {
            throw new BizException(UserError.PRIVACY_REQUEST_STATE);
        }
        // 未执行的任务一并关闭，避免之后的回执把已驳回的请求再完成
        for (PrivacyStore.TaskRow t : store.tasks(requestNo)) {
            store.mark(requestNo, t.module(), t.action(), TaskStatus.NOT_APPLICABLE.name(), null);
        }
        audit(operatorId, "privacy:request:reject", requestNo, Map.of(), why);
        r.rejectReason = why;
        notifyBuyer(r, u -> mails.rejected(r, u.id, u.email));
        return detail(requestNo);
    }

    @Override
    @Transactional
    public PrivacyRequestDetail retry(String requestNo, long operatorId) {
        com.yuanyuan.user.infrastructure.PrivacyRequestRow r = requireOpen(requestNo);
        List<String> open = store.openModules(requestNo);
        dispatcher.redispatch(r, open);
        audit(operatorId, "privacy:request:retry", requestNo, Map.of("modules", String.join(",", open)), null);
        return detail(requestNo);
    }

    @Override
    @Transactional
    public PrivacyRequestDetail markTask(
            String requestNo, String module, String action, String status, String note, long operatorId) {
        requireOpen(requestNo);
        TaskStatus st;
        try {
            st = TaskStatus.valueOf(String.valueOf(status));
        } catch (IllegalArgumentException e) {
            throw invalid("taskStatus");
        }
        if (st == TaskStatus.PENDING || module == null || action == null) {
            throw invalid("taskStatus");
        }
        // 人工备注只给内部看：不写 retained_reason，否则会作为“依法保留”说明进入买家的完成通知（变更 iteration-5 #770）
        if (store.mark(requestNo, module, action, st.name(), note) == 0) {
            throw new BizException(UserError.PRIVACY_REQUEST_STATE);
        }
        audit(
                operatorId,
                "privacy:task:mark",
                requestNo,
                Map.of("module", module, "action", action, "status", st.name()),
                note);
        tasks.completeIfSettled(requestNo, null, operatorId);
        return detail(requestNo);
    }

    // ---------------------------------------------------------------- 法律保留

    @Override
    @Transactional
    public PrivacyRequestDetail submitDeleteOnBehalf(long userId, String requestId, String reason, long operatorId) {
        String why = requireText(reason, "reasonRequired");
        // 请求号、用户是否存在由 submit 校验（与买家自己提交同一套）
        // 与买家自己提交同一流程（登录态即视为已验证）；来源记在审计里
        PrivacyRequestApi.SubmitResult r = submitter.submit(new PrivacyRequestApi.SubmitPrivacyRequestCommand(
                requestId == null ? null : "adm:" + requestId.trim(),
                PrivacyRequestType.DELETE,
                userId,
                null,
                null,
                false,
                null,
                null));
        audit(
                operatorId,
                "privacy:request:create-on-behalf",
                r.requestNo(),
                Map.of("userId", String.valueOf(userId), "type", "DELETE"),
                why);
        return detail(r.requestNo());
    }

    @Override
    @Transactional
    public LegalHoldView createHold(String scopeType, String scopeId, String reason, long operatorId) {
        String why = requireText(reason, "reasonRequired");
        String scope = scopeType == null ? null : scopeType.trim().toUpperCase(java.util.Locale.ROOT);
        if (scope == null || !SCOPES.contains(scope) || scopeId == null || scopeId.isBlank() || scopeId.length() > 64) {
            throw invalid("scope");
        }
        String no = store.insertHold(scope, scopeId.trim(), why, operatorId);
        audit(operatorId, "privacy:hold:create", no, Map.of("scopeType", scope, "scopeId", scopeId.trim()), why);
        return PrivacyStore.view(store.hold(no));
    }

    @Override
    @Transactional
    public LegalHoldView releaseHold(String holdNo, String reason, long operatorId) {
        String why = requireText(reason, "reasonRequired");
        PrivacyStore.HoldRow h = store.hold(holdNo);
        if (h == null) {
            throw new BizException(UserError.PRIVACY_HOLD_NOT_FOUND);
        }
        if (store.releaseHold(holdNo, why, operatorId) == 0) {
            throw new BizException(UserError.PRIVACY_REQUEST_STATE);
        }
        audit(
                operatorId,
                "privacy:hold:release",
                holdNo,
                Map.of("scopeType", h.scopeType(), "scopeId", h.scopeId()),
                why);
        return PrivacyStore.view(store.hold(holdNo));
    }

    @Override
    public List<LegalHoldView> listHolds(boolean activeOnly) {
        return store.holds(activeOnly).stream().map(PrivacyStore::view).toList();
    }

    // ---------------------------------------------------------------- 同意与数据清单

    @Override
    public ConsentLookup consents(String subjectType, String subjectId) {
        String type = "VISITOR".equals(subjectType) ? "VISITOR" : "USER";
        if (subjectId == null || subjectId.isBlank() || subjectId.length() > 64) {
            throw invalid("scope");
        }
        List<ConsentStateView> current = jdbc.sql("""
                        SELECT purpose, status, text_version, updated_at FROM consent_state
                         WHERE subject_type = :t AND subject_id = :id ORDER BY purpose""")
                .param("t", type)
                .param("id", subjectId.trim())
                .query((rs, i) -> new ConsentStateView(
                        rs.getString("purpose"),
                        rs.getString("status"),
                        rs.getString("text_version"),
                        rs.getTimestamp("updated_at").toLocalDateTime().toInstant(ZoneOffset.UTC)))
                .list();
        List<ConsentRecordView> records = jdbc.sql("""
                        SELECT purpose, status, source, text_version, ip, created_at, channel FROM consent_record
                         WHERE subject_type = :t AND subject_id = :id ORDER BY created_at DESC LIMIT 100""")
                .param("t", type)
                .param("id", subjectId.trim())
                .query((rs, i) -> new ConsentRecordView(
                        rs.getString("purpose"),
                        rs.getString("status"),
                        rs.getString("source"),
                        rs.getString("text_version"),
                        maskIp(rs.getString("ip")),
                        rs.getTimestamp("created_at").toLocalDateTime().toInstant(ZoneOffset.UTC),
                        rs.getString("channel")))
                .list();
        return new ConsentLookup(type, subjectId.trim(), current, records);
    }

    @Override
    public List<DataInventoryItem> inventory() {
        return store.inventory().stream()
                .map(i -> new DataInventoryItem(
                        i.module(),
                        i.tableName(),
                        i.fieldName(),
                        i.category(),
                        i.sensitive(),
                        i.retention(),
                        i.deletionMethod(),
                        i.legalHoldApplicable(),
                        i.handler(),
                        i.retainedReason()))
                .toList();
    }

    // ---------------------------------------------------------------- 内部

    private PrivacyRequestRow row(com.yuanyuan.user.infrastructure.PrivacyRequestRow r) {
        Instant due = instant(r.dueAt);
        Instant ext = instant(r.extendedDueAt);
        boolean open = PrivacyRequestStatus.RECEIVED.name().equals(r.status)
                || PrivacyRequestStatus.IN_PROGRESS.name().equals(r.status);
        return new PrivacyRequestRow(
                r.requestNo,
                PrivacyRequestType.valueOf(r.type),
                r.subjectUserId,
                r.channel,
                r.jurisdiction,
                r.verificationStatus,
                PrivacyRequestStatus.valueOf(r.status),
                instant(r.receivedAt),
                due,
                ext,
                instant(r.completedAt),
                open ? PrivacyRules.daysLeft(PrivacyRules.effectiveDue(due, ext), clock.instant()) : 0);
    }

    private com.yuanyuan.user.infrastructure.PrivacyRequestRow require(String requestNo) {
        com.yuanyuan.user.infrastructure.PrivacyRequestRow r = requestNo == null
                ? null
                : requests.selectOne(new QueryWrapper<com.yuanyuan.user.infrastructure.PrivacyRequestRow>()
                        .eq("request_no", requestNo));
        if (r == null) {
            throw new BizException(UserError.PRIVACY_REQUEST_NOT_FOUND);
        }
        return r;
    }

    private com.yuanyuan.user.infrastructure.PrivacyRequestRow requireOpen(String requestNo) {
        // 与模块回执串行化（PrivacyTaskService.reportTask 同样先锁请求行）
        store.lockRequest(requestNo);
        com.yuanyuan.user.infrastructure.PrivacyRequestRow r = require(requestNo);
        if (!PrivacyRequestStatus.RECEIVED.name().equals(r.status)
                && !PrivacyRequestStatus.IN_PROGRESS.name().equals(r.status)) {
            throw new BizException(UserError.PRIVACY_REQUEST_STATE);
        }
        return r;
    }

    private void notifyBuyer(
            com.yuanyuan.user.infrastructure.PrivacyRequestRow r, java.util.function.Consumer<UserRow> send) {
        if (r.subjectUserId == null) {
            return;
        }
        UserRow u = users.selectById(r.subjectUserId);
        if (u != null && u.email != null) {
            send.accept(u);
        }
    }

    private void audit(long operatorId, String action, String target, Map<String, Object> detail, String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operatorId,
                null,
                action,
                action.startsWith("privacy:hold") ? "LEGAL_HOLD" : "PRIVACY_REQUEST",
                target,
                new LinkedHashMap<>(detail),
                PrivacyStore.truncate(reason, 255),
                null));
    }

    private static Integer affected(String resultJson) {
        if (resultJson == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"affectedRows\"\\s*:\\s*(\\d+)")
                .matcher(resultJson);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    private static String maskIp(String ip) {
        return ip == null ? null : PiiMasker.maskIp(ip);
    }

    private static String requireText(String s, String variant) {
        if (s == null || s.isBlank()) {
            throw invalid(variant);
        }
        return s.trim();
    }

    private static BizException invalid(String variant) {
        return new BizException(
                UserError.PRIVACY_INPUT_INVALID, MessageText.variant(UserError.PRIVACY_INPUT_INVALID, variant));
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime ldt(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
