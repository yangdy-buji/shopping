package com.yuanyuan.agent.application;

import static com.yuanyuan.agent.application.ActionSupport.FLAG_EXECUTION_FAILED;
import static com.yuanyuan.agent.application.ActionSupport.FLAG_KILL_SWITCH;
import static com.yuanyuan.agent.application.ActionSupport.FLAG_OVER_LIMIT;
import static com.yuanyuan.agent.application.ActionSupport.FLAG_SHADOW;
import static com.yuanyuan.agent.application.ActionSupport.FLAG_TAINTED;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.agent.domain.ActionPolicyResolver.Resolved;
import com.yuanyuan.agent.domain.Hashes;
import com.yuanyuan.agent.domain.LimitCheck;
import com.yuanyuan.agent.infrastructure.ActionRepository;
import com.yuanyuan.agent.infrastructure.ActionRepository.InboxRow;
import com.yuanyuan.agent.infrastructure.ActionRepository.RunRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.id.IdGenerator;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 动作网关（平台 SPI 计划 N2 步骤 3，设计变更 platform-spi #520–#539）。一次提交在一个事务里：先插动作记录（幂等键唯一，重复返回首次结果）→ 校验 →
 * 试运行 → 取策略 → 按级别写收件箱或在限额内执行（计数占用、执行、记录、事件同一事务，执行失败一起回滚，再另起事务按 L1 进收件箱并标「执行失败」）。
 */
@Service
class ActionGateway implements ActionGatewayApi {

    private static final Logger log = LoggerFactory.getLogger(ActionGateway.class);

    static final int MAX_KEY = 128;
    static final int SUMMARY_MAX = 200;

    private final ActionSupport support;
    private final ActionRepository repo;
    private final ActionPolicyService policies;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final MeterRegistry meters;

    ActionGateway(
            ActionSupport support,
            ActionRepository repo,
            ActionPolicyService policies,
            IdGenerator ids,
            TransactionTemplate tx,
            MeterRegistry meters) {
        this.support = support;
        this.repo = repo;
        this.policies = policies;
        this.ids = ids;
        this.tx = tx;
        this.meters = meters;
    }

    @Override
    public ActionSubmitResult submit(ActionRequest req) {
        if (!support.gatewayOn()) {
            throw new BizException(AgentError.AGT_GATEWAY_DISABLED);
        }
        if (req == null
                || req.biz() == null
                || blank(req.idempotencyKey())
                || req.idempotencyKey().length() > MAX_KEY
                || blank(req.source())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        AgentAction<Object, Object> action = support.action(req.actionCode());
        Optional<RunRow> existing = repo.runByKey(req.idempotencyKey());
        if (existing.isPresent()) {
            return result(existing.get(), true);
        }
        Prepared p = prepare(action, req);
        try {
            ActionSubmitResult r = tx.execute(s -> handle(action, req, p));
            count(req.actionCode(), r.status());
            return r;
        } catch (DuplicateKeyException e) {
            return result(repo.runByKey(req.idempotencyKey()).orElseThrow(() -> e), true);
        } catch (AutoExecutionFailed e) {
            // 自动执行失败：整个事务已回滚（含计数占用），改按 L1 进收件箱，由人决定重试或驳回
            log.warn(
                    "auto execution of AI action {} failed, routed to inbox: {}",
                    req.actionCode(),
                    e.getCause().toString());
            Prepared fallback = p.downgrade(ActionLevel.L1, FLAG_EXECUTION_FAILED);
            ActionSubmitResult r = tx.execute(s -> record(req, fallback, "PENDING", "PREPARED"));
            count(req.actionCode(), r.status());
            return r;
        }
    }

    @Override
    public boolean enabled() {
        return support.gatewayOn();
    }

    /** 校验与试运行的结果 + 生效策略与降级。 */
    record Prepared(
            String inputJson,
            Object input,
            ValidationResult validation,
            DryRunResult dryRun,
            Resolved resolved,
            ActionLevel level,
            Set<String> flags) {

        Prepared downgrade(ActionLevel to, String flag) {
            Set<String> f = new LinkedHashSet<>(flags);
            f.add(flag);
            return new Prepared(inputJson, input, validation, dryRun, resolved, level.cap(to), f);
        }
    }

    private Prepared prepare(AgentAction<Object, Object> action, ActionRequest req) {
        String inputJson = req.inputJson() == null ? "null" : support.normalize(req.inputJson());
        Optional<Object> input = support.parse(action, req.inputJson());
        if (input.isEmpty()) {
            return new Prepared(
                    inputJson, null, ValidationResult.fail("input.malformed"), null, null, ActionLevel.L0, Set.of());
        }
        ValidationResult v = action.validate(input.get(), req.biz());
        if (!v.valid()) {
            return new Prepared(inputJson, input.get(), v, null, null, ActionLevel.L0, Set.of());
        }
        DryRunResult dry = action.dryRun(input.get());
        Resolved resolved = policies.resolve(action.code(), req.biz().identity());
        ActionLevel level = resolved.level();
        Set<String> flags = new LinkedHashSet<>();
        if (support.suggestOnly()) {
            level = ActionLevel.L0;
            flags.add(FLAG_KILL_SWITCH);
        }
        if (req.taintedInput() && level.compareTo(ActionLevel.L1) > 0) {
            level = ActionLevel.L1;
            flags.add(FLAG_TAINTED);
        }
        return new Prepared(inputJson, input.get(), v, dry, resolved, level, flags);
    }

    private ActionSubmitResult handle(AgentAction<Object, Object> action, ActionRequest req, Prepared p) {
        if (!p.validation().valid()) {
            return record(req, p, "REJECTED", null);
        }
        return switch (p.level()) {
            case L0 -> record(req, p, "SUGGESTED", "SUGGESTION");
            case L1 -> record(req, p, "PENDING", "PREPARED");
            case L2, L3 -> automatic(action, req, p);
        };
    }

    private ActionSubmitResult automatic(AgentAction<Object, Object> action, ActionRequest req, Prepared p) {
        if (!reserve(action, req, p)) {
            return record(req, p.downgrade(ActionLevel.L1, FLAG_OVER_LIMIT), "PENDING", "PREPARED");
        }
        if (p.resolved().policy().shadow()) {
            // 影子模式：只记「如果自动执行会做什么」，同时按 L1 进收件箱由人决定；人的决定由 ShadowRecorder 对比
            return record(req, p.downgrade(ActionLevel.L1, FLAG_SHADOW), "SHADOWED", "PREPARED");
        }
        ActionSubmitResult pending = record(req, p, "PENDING", null);
        RunRow run = repo.run(pending.runId()).orElseThrow();
        ActionSupport.Executed done;
        try {
            done = support.execute(action, p.input(), run.id(), 0L);
        } catch (RuntimeException e) {
            throw new AutoExecutionFailed(e);
        }
        LocalDateTime now = support.now();
        repo.markExecuted(
                run.id(), List.of("PENDING"), null, done.resultJson(), done.rollbackHandleJson(), true, 0L, null, now);
        long itemId = ids.nextId();
        repo.insertInbox(inbox(itemId, run, "EXECUTED", "NOTICE", p), now);
        support.inboxCreated(itemId, run.id(), run.actionCode(), "EXECUTED", run.flags(), run.bizCode());
        support.published(run, p.level().name(), true, 0L);
        return new ActionSubmitResult(
                run.id(), "EXECUTED", itemId, p.level(), p.resolved().level(), source(p), p.flags(), List.of(), false);
    }

    /** 按限额占用计数；任一超限撤回已占用的并返回 false。单次类限额当场判定。 */
    private boolean reserve(AgentAction<Object, Object> action, ActionRequest req, Prepared p) {
        LimitCheck.Plan plan =
                LimitCheck.plan(action.limits(), p.resolved().policy().limits(), p.dryRun(), support.businessDay());
        if (plan.violation().isPresent()) {
            return false;
        }
        LocalDateTime now = support.now();
        String biz = req.biz().identity().code();
        List<LimitCheck.Reservation> taken = new ArrayList<>();
        for (LimitCheck.Reservation r : plan.reservations()) {
            boolean ok = repo.reserve(
                    action.code(),
                    biz,
                    r.scopeKey(),
                    r.window(),
                    r.windowStart(),
                    r.maxCount(),
                    r.maxAmount(),
                    r.amount(),
                    now);
            if (!ok) {
                for (LimitCheck.Reservation t : taken) {
                    repo.release(action.code(), biz, t.scopeKey(), t.window(), t.windowStart(), t.amount(), now);
                }
                return false;
            }
            taken.add(r);
        }
        return true;
    }

    /** 写动作记录（与收件箱条目，{@code inboxType} 为空则不写）。 */
    private ActionSubmitResult record(ActionRequest req, Prepared p, String status, String inboxType) {
        LocalDateTime now = support.now();
        long runId = ids.nextId();
        String evidence = req.evidence();
        RunRow run = new RunRow(
                runId,
                req.actionCode(),
                req.biz().identity().code(),
                req.idempotencyKey(),
                req.source(),
                req.aiCallId(),
                blank(evidence) ? null : Hashes.sha256(evidence),
                blank(evidence) ? null : abbreviate(evidence.strip()),
                req.taintedInput(),
                p.inputJson(),
                null,
                p.level().name(),
                p.resolved() == null
                        ? ActionLevel.L0.name()
                        : p.resolved().level().name(),
                source(p),
                ActionSupport.csv(p.flags()),
                p.dryRun() == null ? "" : truncate(p.dryRun().target(), 128),
                p.dryRun() == null ? null : support.write(p.dryRun()),
                p.validation().valid()
                        ? null
                        : abbreviate(String.join(",", p.validation().errors())),
                null,
                null,
                false,
                null,
                status,
                null,
                null,
                null,
                null,
                0,
                now);
        repo.insertRun(run, now);
        Long itemId = null;
        if (inboxType != null) {
            itemId = ids.nextId();
            repo.insertInbox(inbox(itemId, run, inboxType, "PENDING", p), now);
            support.inboxCreated(itemId, runId, run.actionCode(), inboxType, run.flags(), run.bizCode());
        }
        return new ActionSubmitResult(
                runId,
                status,
                itemId,
                p.level(),
                p.resolved() == null ? ActionLevel.L0 : p.resolved().level(),
                source(p),
                p.flags(),
                p.validation().errors(),
                false);
    }

    private static InboxRow inbox(long id, RunRow run, String type, String status, Prepared p) {
        return new InboxRow(
                id,
                run.id(),
                run.actionCode(),
                run.bizCode(),
                type,
                status,
                p.level().name(),
                source(p),
                run.flags(),
                run.target(),
                run.evidenceSummary(),
                p.dryRun() == null ? null : abbreviate(p.dryRun().summary()),
                null,
                null,
                null,
                null,
                null,
                0,
                null);
    }

    private ActionSubmitResult result(RunRow run, boolean duplicate) {
        Long itemId = repo.inboxByRun(run.id()).map(InboxRow::id).orElse(null);
        List<String> errors = run.validationError() == null
                ? List.of()
                : List.of(run.validationError().split(","));
        return new ActionSubmitResult(
                run.id(),
                run.status(),
                itemId,
                ActionLevel.valueOf(run.level()),
                ActionLevel.valueOf(run.policyLevel()),
                run.levelSource(),
                ActionSupport.flags(run.flags()),
                errors,
                duplicate);
    }

    private void count(String action, String status) {
        meters.counter("shop.agent.action_submit", "action", action, "status", status)
                .increment();
    }

    private static String source(Prepared p) {
        return p.resolved() == null || p.resolved().source() == null
                ? ""
                : p.resolved().source();
    }

    static String abbreviate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= SUMMARY_MAX ? s : s.substring(0, SUMMARY_MAX) + "…";
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** 自动执行时动作抛错：让事务回滚后改走收件箱。 */
    static final class AutoExecutionFailed extends RuntimeException {
        AutoExecutionFailed(RuntimeException cause) {
            super(cause);
        }
    }
}
