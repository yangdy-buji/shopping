package com.yuanyuan.growth.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.growth.application.GrowthGateway;
import com.yuanyuan.growth.application.PostGatewayFlow.ResumeRequest;
import com.yuanyuan.growth.application.PostReviewService;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 动作 {@code post.resume}「暂停的帖子重新排期」（平台 SPI 计划 AGW，接 G4 #762：恢复建议写收件箱、重新排期经网关；起始 L1）。商品恢复可售时由规则提交
 * （来源 ROLE:system），批准委托 {@link PostReviewService#resumeCurrent}（重跑自动检查后为未发出的变体重新写任务）。
 *
 * <p>风险四问：重新排期后帖子会发出去（收不回）、买家看得到、有平台规则风险 → 起始不超过 L1，不可撤销。
 */
@Component
class PostResumeAction implements AgentAction<ResumeRequest, PostResumeAction.Output> {

    record Output(long postId) {}

    private final PostReviewService review;

    PostResumeAction(PostReviewService review) {
        this.review = review;
    }

    @Override
    public String code() {
        return GrowthGateway.POST_RESUME;
    }

    @Override
    public String name() {
        return "暂停的帖子重新排期";
    }

    @Override
    public Class<ResumeRequest> inputType() {
        return ResumeRequest.class;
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
    public ValidationResult validate(ResumeRequest input, BizContext biz) {
        try {
            review.requirePaused(input.postId(), input.pausedAtMs());
            return ValidationResult.ok();
        } catch (BizException e) {
            return ValidationResult.fail(e.code());
        }
    }

    @Override
    public DryRunResult dryRun(ResumeRequest input) {
        PostRow p = review.requirePaused(input.postId(), input.pausedAtMs());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("postId", String.valueOf(p.id()));
        details.put("title", p.title());
        details.put(
                "scheduledAt",
                input.scheduledAt() == null ? null : input.scheduledAt().toString());
        String title = p.title() == null || p.title().isBlank() ? p.topic() : p.title();
        return new DryRunResult(
                GrowthGateway.post(p.id()),
                "\"" + (title == null ? "" : title) + "\" PAUSED → SCHEDULED",
                details,
                null,
                null);
    }

    @Override
    public Output execute(ResumeRequest input, String idempotencyKey, long operatorId) {
        review.resumeCurrent(input.postId(), input.scheduledAt(), operatorId);
        return new Output(input.postId());
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output output) {
        return Optional.empty();
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        throw new UnsupportedOperationException("post.resume is not reversible");
    }
}
