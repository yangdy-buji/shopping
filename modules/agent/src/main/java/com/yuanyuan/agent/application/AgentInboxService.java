package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxScope;
import com.yuanyuan.agent.api.RejectReason;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.agent.infrastructure.ActionRepository;
import com.yuanyuan.agent.infrastructure.ActionRepository.InboxRow;
import com.yuanyuan.agent.infrastructure.ActionRepository.RunRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.events.agent.ActionRolledBack;
import com.yuanyuan.events.agent.InboxItemDecided;
import com.yuanyuan.spi.BizContext;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 收件箱（平台 SPI 计划 N2 步骤 4）：批准、修改后批准、驳回、批量批准与一键撤销。批准先以条件更新（WHERE status = 'PENDING' AND version）占住条目，
 * 再校验、执行与记录，全部在一个事务里，执行失败一起回滚（条目仍待处理）。
 */
@Service
class AgentInboxService implements InboxApi {

    private final ActionSupport support;
    private final ActionRepository repo;
    private final ActionCatalog catalog;
    private final ShadowRecorder shadow;
    private final TransactionTemplate tx;

    AgentInboxService(
            ActionSupport support,
            ActionRepository repo,
            ActionCatalog catalog,
            ShadowRecorder shadow,
            TransactionTemplate tx) {
        this.support = support;
        this.repo = repo;
        this.catalog = catalog;
        this.shadow = shadow;
        this.tx = tx;
    }

    @Override
    public PageResult<InboxItemView> list(InboxFilter filter, PageQuery page) {
        InboxFilter f = filter == null ? new InboxFilter(null, null, null) : filter;
        String source = source(f.source());
        boolean csOnly = f.scope() == InboxScope.CUSTOMER_SERVICE;
        long total = repo.countInbox(f.status(), f.type(), f.actionCode(), source, csOnly);
        List<InboxItemView> items = repo
                .listInbox(
                        f.status(),
                        f.type(),
                        f.actionCode(),
                        source,
                        csOnly,
                        (page.page() - 1) * page.size(),
                        page.size())
                .stream()
                .map(i -> view(i, repo.run(i.runId()).orElseThrow()))
                .toList();
        return PageResult.of(items, total, page);
    }

    /** 来源筛选：只给角色名时补 {@code ROLE:} 前缀。 */
    static String source(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String v = s.strip();
        return v.startsWith("ROLE:") || v.startsWith("USER:") ? v : "ROLE:" + v;
    }

    @Override
    public InboxItemView get(long itemId) {
        InboxRow item = item(itemId);
        return view(item, repo.run(item.runId()).orElseThrow());
    }

    @Override
    public Optional<String> runActionCode(long runId) {
        return repo.run(runId).map(RunRow::actionCode);
    }

    @Override
    public List<InboxItemView> pending(String actionCode, String target) {
        if (actionCode == null || target == null || target.isBlank()) {
            return List.of();
        }
        return repo.pendingInbox(actionCode, target).stream()
                .map(i -> view(i, repo.run(i.runId()).orElseThrow()))
                .toList();
    }

    @Override
    public InboxItemView approve(long itemId, long operatorId) {
        return tx.execute(s -> doApprove(itemId, null, operatorId));
    }

    @Override
    public InboxItemView approveWithEdit(long itemId, String editedInputJson, long operatorId) {
        if (editedInputJson == null || editedInputJson.isBlank()) {
            throw new BizException(AgentError.AGT_ACTION_INVALID_INPUT);
        }
        return tx.execute(s -> doApprove(itemId, editedInputJson, operatorId));
    }

    private InboxItemView doApprove(long itemId, String edited, long operatorId) {
        InboxRow item = item(itemId);
        if ("SUGGESTION".equals(item.type())) {
            throw new BizException(AgentError.AGT_INBOX_NOT_EXECUTABLE);
        }
        if (!"PENDING".equals(item.status()) || !"PREPARED".equals(item.type())) {
            throw new BizException(AgentError.AGT_INBOX_ALREADY_DECIDED);
        }
        RunRow run = repo.run(item.runId()).orElseThrow();
        AgentAction<Object, Object> action = support.action(run.actionCode());
        String inputJson = edited == null ? run.inputJson() : support.normalize(edited);
        Object input = support.parse(action, inputJson).orElseThrow(() -> invalid(List.of("input.malformed")));
        // 人批准时再校验一次：从准备到批准之间对象可能已变化
        ValidationResult v = action.validate(input, BizContext.of(run.bizCode()));
        if (!v.valid()) {
            throw invalid(v.errors());
        }
        boolean withoutEdit = edited == null || inputJson.equals(run.inputJson());
        LocalDateTime now = support.now();
        if (repo.decideInbox(item.id(), item.version(), "APPROVED", operatorId, null, null, withoutEdit, now) == 0) {
            throw new BizException(AgentError.AGT_INBOX_ALREADY_DECIDED);
        }
        String shadowDecision = shadow.decide(run.actionCode(), run.status(), withoutEdit);
        ActionSupport.Executed done = support.execute(action, input, run.id(), operatorId);
        if (repo.markExecuted(
                        run.id(),
                        ActionSupport.DECIDABLE,
                        withoutEdit ? null : inputJson,
                        done.resultJson(),
                        done.rollbackHandleJson(),
                        false,
                        operatorId,
                        shadowDecision,
                        now)
                == 0) {
            throw new BizException(AgentError.AGT_INBOX_ALREADY_DECIDED);
        }
        support.published(run, ActionLevel.L1.name(), false, operatorId);
        decided(item, run, "APPROVED", null, operatorId);
        return get(itemId);
    }

    @Override
    public InboxItemView reject(long itemId, RejectReason reason, String note, long operatorId) {
        RejectReason r = reason == null ? RejectReason.OTHER : reason;
        String n = note == null || note.isBlank() ? null : ActionGateway.abbreviate(note.strip());
        return tx.execute(s -> {
            InboxRow item = item(itemId);
            if (!"PENDING".equals(item.status())) {
                throw new BizException(AgentError.AGT_INBOX_ALREADY_DECIDED);
            }
            RunRow run = repo.run(item.runId()).orElseThrow();
            LocalDateTime now = support.now();
            if (repo.decideInbox(item.id(), item.version(), "REJECTED", operatorId, r.name(), n, null, now) == 0) {
                throw new BizException(AgentError.AGT_INBOX_ALREADY_DECIDED);
            }
            String shadowDecision = shadow.decide(run.actionCode(), run.status(), false);
            repo.markStatus(run.id(), List.of("PENDING", "SHADOWED", "SUGGESTED"), "DISCARDED", shadowDecision, now);
            decided(item, run, "REJECTED", r.name(), operatorId);
            return get(itemId);
        });
    }

    @Override
    public List<BatchItemResult> batchApprove(List<Long> itemIds, long operatorId) {
        List<BatchItemResult> out = new ArrayList<>();
        for (Long id : itemIds == null ? List.<Long>of() : itemIds) {
            try {
                approve(id, operatorId);
                out.add(new BatchItemResult(id, true, null));
            } catch (BizException e) {
                out.add(new BatchItemResult(id, false, e.code(), errorsOf(e)));
            }
        }
        return out;
    }

    @Override
    public InboxItemView rollback(long runId, long operatorId) {
        return tx.execute(s -> {
            RunRow run = repo.run(runId).orElseThrow(() -> new BizException(AgentError.AGT_ACTION_RUN_NOT_FOUND));
            if (!"EXECUTED".equals(run.status()) || run.rollbackHandle() == null) {
                throw new BizException(AgentError.AGT_ROLLBACK_NOT_AVAILABLE);
            }
            AgentAction<Object, Object> action = support.action(run.actionCode());
            LocalDateTime now = support.now();
            if (repo.markRolledBack(run.id(), operatorId, now) == 0) {
                throw new BizException(AgentError.AGT_ROLLBACK_NOT_AVAILABLE);
            }
            Map<String, String> data = support.readStringMap(run.rollbackHandle());
            action.rollback(new RollbackHandle(data), ActionSupport.rollbackKey(run.id()), operatorId);
            support.publish(new ActionRolledBack(
                    UUID.randomUUID().toString(),
                    String.valueOf(run.id()),
                    support.instant(),
                    run.actionCode(),
                    run.target(),
                    operatorId,
                    run.bizCode()));
            return repo.inboxByRun(run.id())
                    .map(i -> view(i, repo.run(runId).orElseThrow()))
                    .orElse(null);
        });
    }

    /** 再校验不通过时的原因码（details.errors，逗号分隔）。 */
    static List<String> errorsOf(BizException e) {
        Object v = e.details() == null ? null : e.details().get("errors");
        if (v == null || v.toString().isBlank()) {
            return List.of();
        }
        return List.of(v.toString().split(","));
    }

    /** 条目被人处理（AI1，platform-spi #565）：与处理同一事务发事件，业务模块据此收尾中间状态。 */
    private void decided(InboxRow item, RunRow run, String decision, String reason, long operatorId) {
        support.publish(new InboxItemDecided(
                UUID.randomUUID().toString(),
                String.valueOf(item.id()),
                support.instant(),
                run.id(),
                run.actionCode(),
                item.target(),
                decision,
                reason,
                operatorId,
                run.bizCode()));
    }

    private InboxRow item(long itemId) {
        return repo.inbox(itemId).orElseThrow(() -> new BizException(AgentError.AGT_INBOX_ITEM_NOT_FOUND));
    }

    private static BizException invalid(List<String> errors) {
        return new BizException(
                AgentError.AGT_ACTION_INVALID_INPUT,
                AgentError.AGT_ACTION_INVALID_INPUT.defaultMessage(),
                Map.of("errors", String.join(",", errors)));
    }

    private InboxItemView view(InboxRow i, RunRow run) {
        Optional<AgentAction<?, ?>> action = catalog.get(i.actionCode());
        String impactJson = null;
        if (run.dryRunJson() != null) {
            Map<String, Object> dry = support.readObjectMap(run.dryRunJson());
            Object details = dry.get("details");
            impactJson = details == null ? null : support.write(details);
        }
        return new InboxItemView(
                i.id(),
                i.runId(),
                i.actionCode(),
                action.map(AgentAction::name).orElse(i.actionCode()),
                i.bizCode(),
                i.type(),
                i.status(),
                run.status(),
                ActionLevel.valueOf(i.level()),
                ActionLevel.valueOf(run.policyLevel()),
                i.levelSource(),
                ActionSupport.flags(i.flags()),
                run.source(),
                i.target(),
                i.summary(),
                i.impact(),
                impactJson,
                run.inputJson(),
                run.executedInputJson(),
                "EXECUTED".equals(run.status()) && run.rollbackHandle() != null,
                run.shadowDecision(),
                i.rejectReason(),
                i.rejectNote(),
                i.decidedBy(),
                instant(i.decidedAt()),
                i.approvedWithoutEdit(),
                run.executedBy(),
                instant(run.executedAt()),
                instant(run.rolledBackAt()),
                instant(i.createdAt()),
                i.version());
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
