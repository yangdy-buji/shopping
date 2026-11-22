package com.yuanyuan.agent.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@code patrol.finding} 巡检发现（平台 SPI 计划 AI1 第二批步骤 5；AI 自动化页「主动巡检：发现的问题连同建议动作一起进收件箱」）。收件箱条目只能经提交产生
 * （同 G3 {@code post.variant.retry} 的先例），所以每条发现是一个 <b>L0 动作</b>：收件箱类型 SUGGESTION、只能忽略；带建议动作的，后台「转为动作」
 * 以预填输入提交建议动作（{@code PatrolApi.convert}）。执行与回滚都不改业务数据（策略被人调到 L1 后批准 = 确认已知悉）。
 *
 * <p>输入：rule、target、title、facts（键值，均为代码格式化的数字与状态）、summary（AI 一句话，可空）、suggestedAction、suggestedInput。
 */
@Component
class PatrolFindingAction implements AgentAction<PatrolFindingAction.Input, PatrolFindingAction.Output> {

    static final String CODE = "patrol.finding";

    record Input(
            String rule,
            String target,
            String title,
            Map<String, String> facts,
            String summary,
            String suggestedAction,
            Map<String, Object> suggestedInput) {}

    record Output(String rule, String target) {}

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "巡检发现";
    }

    @Override
    public Class<Input> inputType() {
        return Input.class;
    }

    @Override
    public LimitSpec limits() {
        return LimitSpec.none();
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(false, false, false, false);
    }

    @Override
    public ValidationResult validate(Input in, BizContext biz) {
        if (in.rule() == null
                || in.rule().isBlank()
                || in.target() == null
                || in.target().isBlank()) {
            return ValidationResult.fail("finding.incomplete");
        }
        if ((in.suggestedAction() == null) != (in.suggestedInput() == null)) {
            return ValidationResult.fail("suggestion.incomplete");
        }
        return ValidationResult.ok();
    }

    @Override
    public DryRunResult dryRun(Input in) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("rule", in.rule());
        if (in.facts() != null) {
            details.putAll(in.facts());
        }
        if (in.suggestedAction() != null) {
            details.put("suggestedAction", in.suggestedAction());
        }
        return new DryRunResult(in.target(), in.title(), details, null, null);
    }

    @Override
    public Output execute(Input in, String idempotencyKey, long operatorId) {
        return new Output(in.rule(), in.target());
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        return Optional.of(new RollbackHandle(Map.of("rule", out.rule(), "target", out.target())));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        // 不改业务数据：撤销只把动作记录置为 ROLLED_BACK
    }
}
