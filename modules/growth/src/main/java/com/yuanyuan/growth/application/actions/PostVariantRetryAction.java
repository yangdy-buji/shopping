package com.yuanyuan.growth.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.growth.application.GrowthGateway;
import com.yuanyuan.growth.application.PostGatewayFlow.RetryRequest;
import com.yuanyuan.growth.application.PostReviewService;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 动作 {@code post.variant.retry}「发布失败后重试」（平台 SPI 计划 AGW，接 G3 #749：失败通知写收件箱）。订阅 PostPublishFailed 由规则提交，起始 L0（只建议：
 * 收件箱里一条发布失败的提示，人决定忽略或去帖子页处理）；升到 L1 后批准即委托 {@link PostReviewService#retryVariant}（重跑自动检查，只为该变体重新写任务）。
 *
 * <p>风险四问：发出去收不回、买家看得到、有平台规则风险 → 不超过 L1，不可撤销。
 */
@Component
class PostVariantRetryAction implements AgentAction<RetryRequest, PostVariantRetryAction.Output> {

    record Output(long postId, long variantId) {}

    private final PostReviewService review;

    PostVariantRetryAction(PostReviewService review) {
        this.review = review;
    }

    @Override
    public String code() {
        return GrowthGateway.VARIANT_RETRY;
    }

    @Override
    public String name() {
        return "社媒帖子发布失败后重试";
    }

    @Override
    public Class<RetryRequest> inputType() {
        return RetryRequest.class;
    }

    @Override
    public LimitSpec limits() {
        return LimitSpec.none();
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(true, false, true, true);
    }

    @Override
    public ValidationResult validate(RetryRequest input, BizContext biz) {
        try {
            review.requireRetryable(input.postId(), input.variantId());
            return ValidationResult.ok();
        } catch (BizException e) {
            return ValidationResult.fail(e.code());
        }
    }

    @Override
    public DryRunResult dryRun(RetryRequest input) {
        VariantRow v = review.requireRetryable(input.postId(), input.variantId());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("postId", String.valueOf(v.postId()));
        details.put("variantId", String.valueOf(v.id()));
        details.put("platform", v.platform());
        details.put("failedAt", String.valueOf(input.failedAtMs()));
        return new DryRunResult(
                GrowthGateway.variant(v.id()),
                "post " + v.postId() + " " + v.platform() + ": FAILED → retry",
                details,
                null,
                null);
    }

    @Override
    public Output execute(RetryRequest input, String idempotencyKey, long operatorId) {
        review.retryVariant(input.postId(), input.variantId(), operatorId);
        return new Output(input.postId(), input.variantId());
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output output) {
        return Optional.empty();
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        throw new UnsupportedOperationException("post.variant.retry is not reversible");
    }
}
