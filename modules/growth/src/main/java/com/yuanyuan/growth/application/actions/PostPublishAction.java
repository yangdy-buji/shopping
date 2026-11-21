package com.yuanyuan.growth.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.growth.application.GrowthGateway;
import com.yuanyuan.growth.application.PostGatewayFlow.PublishRequest;
import com.yuanyuan.growth.application.PostReviewService;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 动作 {@code post.publish}「社媒帖子发布」（平台 SPI 计划 AGW，接 G2 #714；AI 自动化页「定价与营销 → 社媒图文帖」，起始 L1）。帖子「提交审核」经它进
 * 「待我处理」，批准 = 审核通过：委托 {@link PostReviewService#approveCurrent}（重跑自动检查后写发布队列，审核人 = 批准人）。
 *
 * <ul>
 *   <li>校验：引流开关、帖子在审核中且是这一轮提交（原因码 GRW_POST_STATE 等）；
 *   <li>限额键：{@code perDay}（COUNT_PER_DAY，L2 以上时用；每个账号每天的发帖数另由 {@code grw_account.daily_cap} 在执行器控制）；
 *   <li>风险四问：发出去收不回、不涉及金额、买家看得到、有平台规则风险 → 起始不超过 L1，不可撤销（排期中的帖子可在帖子页编辑撤回队列）。
 * </ul>
 */
@Component
class PostPublishAction implements AgentAction<PublishRequest, PostPublishAction.Output> {

    record Output(long postId) {}

    private final PostReviewService review;
    private final GrowthRepository repo;

    PostPublishAction(PostReviewService review, GrowthRepository repo) {
        this.review = review;
        this.repo = repo;
    }

    @Override
    public String code() {
        return GrowthGateway.POST_PUBLISH;
    }

    @Override
    public String name() {
        return "社媒帖子发布（审核通过并排期）";
    }

    @Override
    public Class<PublishRequest> inputType() {
        return PublishRequest.class;
    }

    @Override
    public LimitSpec limits() {
        return new LimitSpec(Map.of("perDay", LimitKind.COUNT_PER_DAY));
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(true, false, true, true);
    }

    @Override
    public ValidationResult validate(PublishRequest input, BizContext biz) {
        try {
            review.requireInReview(input.postId(), input.submittedAtMs());
            return ValidationResult.ok();
        } catch (BizException e) {
            return ValidationResult.fail(e.code());
        }
    }

    @Override
    public DryRunResult dryRun(PublishRequest input) {
        PostRow p = review.requireInReview(input.postId(), input.submittedAtMs());
        List<VariantRow> variants = repo.variantsOf(p.id());
        List<String> platforms =
                variants.stream().map(VariantRow::platform).distinct().toList();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("postId", String.valueOf(p.id()));
        details.put("title", p.title());
        details.put("platforms", platforms);
        details.put("variants", variants.size());
        details.put(
                "scheduledAt", p.scheduledAt() == null ? null : p.scheduledAt().toString());
        String title = p.title() == null || p.title().isBlank() ? p.topic() : p.title();
        return new DryRunResult(
                GrowthGateway.post(p.id()),
                "\"" + (title == null ? "" : title) + "\" → " + String.join(", ", platforms),
                details,
                null,
                null);
    }

    @Override
    public Output execute(PublishRequest input, String idempotencyKey, long operatorId) {
        review.approveCurrent(input.postId(), operatorId);
        return new Output(input.postId());
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output output) {
        return Optional.empty();
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        throw new UnsupportedOperationException("post.publish is not reversible");
    }
}
