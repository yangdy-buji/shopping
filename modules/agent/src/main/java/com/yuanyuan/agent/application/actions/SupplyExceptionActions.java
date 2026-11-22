package com.yuanyuan.agent.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.agent.domain.ReplyRules;
import com.yuanyuan.agent.domain.SkillOutputCheck;
import com.yuanyuan.agent.domain.SupplyTriageRules;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.supply.api.SupplyExceptionApi.Action;
import com.yuanyuan.supply.api.SupplyExceptionApi.ExceptionView;
import com.yuanyuan.supply.api.SupplyExceptionApi.ResolveCommand;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 供应链异常工单分诊（平台 SPI 计划 AI1 第二批；AI 自动化页「订单、履约与供应链 → 供应链异常工单分诊」，目标 L2 仅「重试」「换源」两类）：
 * {@code supply.exception.retry} 与 {@code supply.exception.switch-source}，执行 = {@link SupplyExceptionApi#resolve}（RETRY / SWITCH_SOURCE，
 * 与后台工单页「处理」同一入口；带执行时的工单版本）。
 *
 * <ul>
 *   <li>只处理 {@link SupplyTriageRules} 列出的类型：需人工的采购单（NEEDS_ACTION）、收件失败（INBOX_FAILED，只重试）、超出最高价
 *       （PRICE_ABOVE_MAX，只换源）。<b>涉及钱的一律不生成</b>：付款失败、待充值、成本暂停（恢复货源是定价决定）、拦截取消（要给拦截结果）；
 *   <li>校验：工单存在、未处理、类型允许该处理；说明 ≤ 300、无个人信息；
 *   <li>风险四问：不可撤回（重试会重新下单、换源会作废采购单）、内部可见 → 不可回滚；限额键 {@code perDay}。
 * </ul>
 */
final class SupplyExceptionActions {

    private SupplyExceptionActions() {}

    record Input(Long exceptionId, String note) {}

    record Output(long exceptionId, String action) {}

    abstract static class Base implements AgentAction<Input, Output> {

        private final SupplyExceptionApi exceptions;

        Base(SupplyExceptionApi exceptions) {
            this.exceptions = exceptions;
        }

        abstract Action action();

        abstract Set<String> types();

        @Override
        public Class<Input> inputType() {
            return Input.class;
        }

        @Override
        public LimitSpec limits() {
            return new LimitSpec(Map.of("perDay", LimitKind.COUNT_PER_DAY));
        }

        @Override
        public RiskProfile risk() {
            return new RiskProfile(true, false, false, false);
        }

        @Override
        public ValidationResult validate(Input in, BizContext biz) {
            Optional<ExceptionView> e = find(in.exceptionId());
            if (e.isEmpty()) {
                return ValidationResult.fail("exception.notFound");
            }
            List<String> errors = new ArrayList<>();
            if (SupplyExceptionApi.RESOLVED.equals(e.get().status())) {
                errors.add("exception.resolved");
            }
            if (!types().contains(e.get().type())) {
                errors.add("action.notAllowed");
            }
            errors.addAll(ReplyRules.internalSummary(in.note(), SkillOutputCheck.NOTE_MAX));
            return new ValidationResult(errors);
        }

        @Override
        public DryRunResult dryRun(Input in) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("exceptionId", in.exceptionId());
            details.put("action", action().name());
            find(in.exceptionId()).ifPresent(e -> {
                details.put("type", e.type());
                details.put("ref", e.refType() + ":" + e.refId());
            });
            details.put("note", in.note());
            return new DryRunResult("supply-exception:" + in.exceptionId(), action().name(), details, null, null);
        }

        @Override
        public Output execute(Input in, String idempotencyKey, long operatorId) {
            ExceptionView e = exceptions.get(in.exceptionId());
            exceptions.resolve(new ResolveCommand(
                    e.id(), e.version(), action(), "[AI] " + in.note().strip(), null, operatorId));
            return new Output(e.id(), action().name());
        }

        @Override
        public Optional<RollbackHandle> rollbackHandle(Output out) {
            return Optional.empty();
        }

        @Override
        public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
            throw new UnsupportedOperationException("supply exception handling cannot be undone");
        }

        private Optional<ExceptionView> find(Long id) {
            if (id == null) {
                return Optional.empty();
            }
            try {
                return Optional.ofNullable(exceptions.get(id));
            } catch (BizException ex) {
                return Optional.empty();
            }
        }
    }

    @Component
    static class Retry extends Base {

        Retry(SupplyExceptionApi exceptions) {
            super(exceptions);
        }

        @Override
        public String code() {
            return "supply.exception.retry";
        }

        @Override
        public String name() {
            return "供应链工单：重试";
        }

        @Override
        Action action() {
            return Action.RETRY;
        }

        @Override
        Set<String> types() {
            return SupplyTriageRules.RETRY_TYPES;
        }
    }

    @Component
    static class SwitchSource extends Base {

        SwitchSource(SupplyExceptionApi exceptions) {
            super(exceptions);
        }

        @Override
        public String code() {
            return "supply.exception.switch-source";
        }

        @Override
        public String name() {
            return "供应链工单：换源";
        }

        @Override
        Action action() {
            return Action.SWITCH_SOURCE;
        }

        @Override
        Set<String> types() {
            return SupplyTriageRules.SWITCH_TYPES;
        }
    }
}
