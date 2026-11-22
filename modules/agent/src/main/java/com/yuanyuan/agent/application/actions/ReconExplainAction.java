package com.yuanyuan.agent.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.agent.domain.DigestNumbers;
import com.yuanyuan.agent.domain.ReplyRules;
import com.yuanyuan.agent.domain.SkillOutputCheck;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.payment.api.ReconcileAdminApi;
import com.yuanyuan.payment.api.ReconcileAdminApi.ReconcileDiffQuery;
import com.yuanyuan.payment.api.ReconcileAdminApi.ReconcileDiffView;
import com.yuanyuan.spi.BizContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * {@code recon.explain} 对账差异的原因说明（平台 SPI 计划 AI1 第二批，内部类直接 L2；AI 自动化页「财务与运维 → 对账差异的原因分析：只出说明，不调账」）。
 *
 * <p>支付模块的 {@link ReconcileAdminApi} 只有改状态的处置接口，没有只写备注的入口（卡写「不在本卡给别的模块加写接口」）：说明只存在动作记录里
 * （执行结果），在「待我处理 → 已自动执行」里展示（预期影响 = 原因 + 说明前 200 字），不写 {@code reconcile_diff.note}、不改差异状态（platform-spi #583）。
 * 校验：差异存在且待处理；原因在枚举里；说明 ≤ 500、无个人信息、只出现交给模型的数字。风险四问全低；回滚 = 作废这条说明（只改动作记录状态，不碰支付数据）。
 * 供应链余额对账（S9 的 {@code supply_recon_diff}）未合并，不接。
 */
@Component
class ReconExplainAction implements AgentAction<ReconExplainAction.Input, ReconExplainAction.Output> {

    static final String CODE = "recon.explain";
    static final Set<String> CAUSES =
            Set.of("TIMING", "FEE", "ROUNDING", "MISSING_LOCAL", "MISSING_CHANNEL", "DUPLICATE", "UNKNOWN");

    /** @param numbers 交给模型的数字原文（说明只能用这些数字） */
    record Input(Long diffId, String provider, String day, String cause, String explanation, List<String> numbers) {}

    record Output(long diffId, String cause, String explanation) {}

    private final ReconcileAdminApi reconcile;

    ReconExplainAction(ReconcileAdminApi reconcile) {
        this.reconcile = reconcile;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "对账差异原因说明";
    }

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
        return new RiskProfile(false, false, false, false);
    }

    @Override
    public ValidationResult validate(Input in, BizContext biz) {
        Optional<ReconcileDiffView> d = find(in);
        if (d.isEmpty()) {
            return ValidationResult.fail("diff.notFound");
        }
        List<String> errors = new ArrayList<>();
        if (!"OPEN".equals(d.get().status())) {
            errors.add("diff.notOpen");
        }
        if (!CAUSES.contains(in.cause())) {
            errors.add("cause.invalid");
        }
        errors.addAll(ReplyRules.internalSummary(in.explanation(), SkillOutputCheck.EXPLANATION_MAX));
        if (!DigestNumbers.grounded(
                List.of(in.explanation() == null ? "" : in.explanation()),
                in.numbers() == null ? List.of() : in.numbers(),
                List.of())) {
            errors.add("number.ungrounded");
        }
        return new ValidationResult(errors);
    }

    @Override
    public DryRunResult dryRun(Input in) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("diffId", in.diffId());
        details.put("provider", in.provider());
        details.put("day", in.day());
        details.put("cause", in.cause());
        details.put("explanation", in.explanation());
        return new DryRunResult("recon-diff:" + in.diffId(), in.cause() + ": " + in.explanation(), details, null, null);
    }

    @Override
    public Output execute(Input in, String idempotencyKey, long operatorId) {
        return new Output(in.diffId(), in.cause(), in.explanation());
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        return Optional.of(new RollbackHandle(Map.of("diffId", String.valueOf(out.diffId()))));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        // 说明只在动作记录里：撤销即作废（网关把记录置为 ROLLED_BACK），不碰支付数据
    }

    private Optional<ReconcileDiffView> find(Input in) {
        if (in.diffId() == null || in.provider() == null || in.day() == null) {
            return Optional.empty();
        }
        try {
            LocalDate day = LocalDate.parse(in.day());
            for (int page = 1; page <= 10; page++) {
                var r = reconcile.listDiffs(new ReconcileDiffQuery(in.provider(), day, null, new PageQuery(page, 100)));
                Optional<ReconcileDiffView> hit =
                        r.items().stream().filter(x -> x.id() == in.diffId()).findFirst();
                if (hit.isPresent() || r.items().size() < 100) {
                    return hit;
                }
            }
            return Optional.empty();
        } catch (BizException | java.time.format.DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
