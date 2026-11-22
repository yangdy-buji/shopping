package com.yuanyuan.selection.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.application.DecisionTargets;
import com.yuanyuan.selection.application.ListingGuards;
import com.yuanyuan.selection.application.ListingPublisher;
import com.yuanyuan.selection.application.ListingPublisher.Request;
import com.yuanyuan.selection.domain.LandedCost;
import com.yuanyuan.selection.infrastructure.PipelineRepository.CandidateRow;
import com.yuanyuan.spi.BizContext;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 动作 {@code listing.publish}「新品上架」（平台 SPI 计划 AGW，接 X3 #644；AI 自动化页「选品与商品 → 新品上架」，起始 L1）。今日推荐的「通过并上架」与以后
 * AI 选品员的上架都经它。
 *
 * <ul>
 *   <li>输入：候选、确认的上架内容、售价、库存上限、提交人（{@link Request}）；
 *   <li>校验：X3 的全部护栏（{@link ListingPublisher#check}：开关、候选 PASSED 且没有进行中的决定、内容齐全且只用货源图片、毛利不低于底线、类目开放、
 *       库存上限 ≤ {@code maxStockCap}、当日已上架数 &lt; {@code perDay}），原因码 = 护栏的 SEL_ 错误码；
 *   <li>限额键：{@code perDay}（COUNT_PER_DAY；L1 时网关不计数，护栏按当天已上架数自查）、{@code maxStockCap}（MAGNITUDE_MAX，试运行的幅度 = 库存上限）；
 *   <li>风险四问：建了商品与发品提交收不回（下架另由 {@code listing.delist}）、不涉及金额、买家看得到、有品牌 / 知识产权风险 → 起始不超过 L1，不可撤销；
 *   <li>执行：写决定、上架实例与步骤（同一事务），提交后启动七步流程（提交人记为决定人与发品提交人，批准人记在动作记录上）。
 * </ul>
 */
@Component
class ListingPublishAction implements AgentAction<Request, ListingPublishAction.Output> {

    record Output(long decisionId) {}

    private final ListingPublisher publisher;

    ListingPublishAction(ListingPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public String code() {
        return ListingGuards.ACTION;
    }

    @Override
    public String name() {
        return "新品上架（选品一键上架）";
    }

    @Override
    public Class<Request> inputType() {
        return Request.class;
    }

    @Override
    public LimitSpec limits() {
        Map<String, LimitKind> keys = new LinkedHashMap<>();
        keys.put("perDay", LimitKind.COUNT_PER_DAY);
        keys.put("maxStockCap", LimitKind.MAGNITUDE_MAX);
        return new LimitSpec(keys);
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(true, false, true, true);
    }

    @Override
    public ValidationResult validate(Request input, BizContext biz) {
        try {
            publisher.check(input);
            return ValidationResult.ok();
        } catch (BizException e) {
            return ValidationResult.fail(e.code());
        }
    }

    @Override
    public DryRunResult dryRun(Request input) {
        CandidateRow c = publisher.candidate(input.candidateId());
        LandedCost.Breakdown b = publisher.margin(c, input.price());
        String title = input.content() == null ? c.title() : input.content().title();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("candidateId", String.valueOf(c.id()));
        details.put("title", title);
        details.put("price", input.price().toPlainString());
        details.put("stockCap", input.stockCap());
        details.put("marginRate", b.marginRate().toPlainString());
        details.put("supplierId", String.valueOf(c.supplierId()));
        details.put("extProductId", c.extProductId());
        return new DryRunResult(
                DecisionTargets.candidate(c.id()),
                "\"" + title + "\" $" + input.price().toPlainString() + " × " + input.stockCap(),
                details,
                null,
                BigDecimal.valueOf(input.stockCap()));
    }

    @Override
    public Output execute(Request input, String idempotencyKey, long operatorId) {
        return new Output(publisher.publish(input));
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output output) {
        return Optional.empty();
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        throw new UnsupportedOperationException("listing.publish is not reversible");
    }
}
