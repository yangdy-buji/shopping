package com.yuanyuan.agent.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@code promotion.plan} 促销与优惠券方案（平台 SPI 计划 AI1 第三批；AI 自动化页「定价与营销 → 促销与优惠券方案：起始 L0，预算由人定」）：
 * 只出方案、没有写入口——迁移把策略定为 L0，收件箱 SUGGESTION，人看过后自己在营销后台建活动或券。执行与回滚都不改业务数据。
 * 输入：weekOf（站点业务周的周一）、headline、rationale、ideas（最多 3 条）、productIds（只能是方案依据里给出的商品）。
 */
@Component
class PromotionPlanAction implements AgentAction<PromotionPlanAction.Input, PromotionPlanAction.Output> {

    static final String CODE = "promotion.plan";

    record Input(String weekOf, String headline, String rationale, List<String> ideas, List<Long> productIds) {}

    record Output(String weekOf) {}

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "促销与优惠券方案";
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
        if (in.weekOf() == null || in.headline() == null || in.headline().isBlank()) {
            return ValidationResult.fail("plan.incomplete");
        }
        return ValidationResult.ok();
    }

    @Override
    public DryRunResult dryRun(Input in) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("weekOf", in.weekOf());
        details.put("rationale", in.rationale());
        details.put("ideas", in.ideas() == null ? List.of() : in.ideas());
        details.put("productIds", in.productIds() == null ? List.of() : in.productIds());
        return new DryRunResult("promotion-week:" + in.weekOf(), in.headline(), details, null, null);
    }

    @Override
    public Output execute(Input in, String idempotencyKey, long operatorId) {
        return new Output(in.weekOf());
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        return Optional.of(new RollbackHandle(Map.of("weekOf", out.weekOf())));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        // 方案不改业务数据
    }
}
