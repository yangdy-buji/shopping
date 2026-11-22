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
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewStatus;
import com.yuanyuan.product.api.CustomerReviewModerationApi;
import com.yuanyuan.product.api.CustomerReviewModerationApi.AdminReviewDetail;
import com.yuanyuan.product.api.CustomerReviewModerationApi.DecideCommand;
import com.yuanyuan.spi.BizContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 评价类动作（平台 SPI 计划 AI1 步骤 2；AI 自动化页「售后与客服 → 评价审核 / 评价回复」）。
 *
 * <ul>
 *   <li>{@code review.moderate}（L1，目标 L2）：只能通过——{@link CustomerReviewModerationApi#decide}（pass = true），等同人工审核点「通过」；
 *       AI 判断不该发布时转人、不生成动作（拒绝要给公开规则的原因码，一律人做）。校验：评价待审核、没有待审图片（AI 不看图）、系统规则未命中、
 *       没有未处理的举报。接口没有「改回待审」，标不可回滚。限额键 {@code perDay}；
 *   <li>{@code review.reply}（L1，目标仍 L1）：{@link CustomerReviewModerationApi#reply}（商家 = 平台自营），等同运营在评价页回复。校验：评价已发布、
 *       还没有商家回复（不覆盖已有回复）；正文过 {@link ReplyRules#reviewReply}（另禁止提订单号、要求改评删评、给奖励）。对外可见，不可回滚。限额键 {@code perDay}。
 * </ul>
 */
final class ReviewActions {

    /** 一期自营：商家 = 平台（seller_id = 1）。 */
    static final long SELF_SELLER = 1L;

    private ReviewActions() {}

    static Optional<AdminReviewDetail> find(CustomerReviewModerationApi reviews, Long reviewId) {
        if (reviewId == null || reviewId <= 0) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(reviews.detail(reviewId));
        } catch (BizException e) {
            return Optional.empty();
        }
    }

    /** @param note AI 给审核员的一句话（不含个人信息），只作依据展示 */
    record ModerateInput(Long reviewId, String note) {}

    record ModerateOutput(long reviewId) {}

    @Component
    static class Moderate implements AgentAction<ModerateInput, ModerateOutput> {

        static final String CODE = "review.moderate";

        private final CustomerReviewModerationApi reviews;

        Moderate(CustomerReviewModerationApi reviews) {
            this.reviews = reviews;
        }

        @Override
        public String code() {
            return CODE;
        }

        @Override
        public String name() {
            return "评价审核通过";
        }

        @Override
        public Class<ModerateInput> inputType() {
            return ModerateInput.class;
        }

        @Override
        public LimitSpec limits() {
            return new LimitSpec(Map.of("perDay", LimitKind.COUNT_PER_DAY));
        }

        @Override
        public RiskProfile risk() {
            return new RiskProfile(true, false, true, false);
        }

        @Override
        public ValidationResult validate(ModerateInput input, BizContext biz) {
            Optional<AdminReviewDetail> d = find(reviews, input.reviewId());
            if (d.isEmpty()) {
                return ValidationResult.fail("review.notFound");
            }
            List<String> errors = new ArrayList<>();
            if (d.get().review().status() != ReviewStatus.PENDING) {
                errors.add("review.notPending");
            }
            if (d.get().media() != null && d.get().media().stream().anyMatch(m -> "PENDING".equals(m.status()))) {
                errors.add("review.mediaPending");
            }
            if (!autoRuleHits(d.get()).isEmpty()) {
                errors.add("ruleHits.present");
            }
            if (d.get().reports() != null && d.get().reports().stream().anyMatch(r -> "OPEN".equals(r.status()))) {
                errors.add("review.reported");
            }
            String note = input.note() == null ? "" : input.note();
            if (note.length() > SkillOutputCheck.MODERATE_NOTE_MAX) {
                errors.add("note.tooLong");
            }
            return new ValidationResult(errors);
        }

        @Override
        public DryRunResult dryRun(ModerateInput input) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reviewId", input.reviewId());
            details.put("decision", "PASS");
            details.put("note", input.note() == null ? "" : input.note());
            return new DryRunResult("review:" + input.reviewId(), "PASS", details, null, null);
        }

        @Override
        public ModerateOutput execute(ModerateInput input, String idempotencyKey, long operatorId) {
            reviews.decide(new DecideCommand(input.reviewId(), true, null, List.of(), operatorId));
            return new ModerateOutput(input.reviewId());
        }

        @Override
        public Optional<RollbackHandle> rollbackHandle(ModerateOutput output) {
            return Optional.empty();
        }

        @Override
        public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
            throw new UnsupportedOperationException("review moderation has no way back to pending");
        }
    }

    /** 系统规则（机审 AUTO）最近一次命中的规则码。 */
    static List<String> autoRuleHits(AdminReviewDetail d) {
        if (d.moderations() == null) {
            return List.of();
        }
        return d.moderations().stream()
                .filter(m -> "AUTO".equalsIgnoreCase(m.stage()) && m.ruleCodes() != null)
                .reduce((a, b) -> b)
                .map(CustomerReviewModerationApi.ModerationItem::ruleCodes)
                .orElse(List.of());
    }

    record ReplyInput(Long reviewId, String content) {}

    record ReplyOutput(long reviewId) {}

    @Component
    static class Reply implements AgentAction<ReplyInput, ReplyOutput> {

        static final String CODE = "review.reply";

        private final CustomerReviewModerationApi reviews;

        Reply(CustomerReviewModerationApi reviews) {
            this.reviews = reviews;
        }

        @Override
        public String code() {
            return CODE;
        }

        @Override
        public String name() {
            return "回复评价";
        }

        @Override
        public Class<ReplyInput> inputType() {
            return ReplyInput.class;
        }

        @Override
        public LimitSpec limits() {
            return new LimitSpec(Map.of("perDay", LimitKind.COUNT_PER_DAY));
        }

        @Override
        public RiskProfile risk() {
            return new RiskProfile(true, false, true, false);
        }

        @Override
        public ValidationResult validate(ReplyInput input, BizContext biz) {
            Optional<AdminReviewDetail> d = find(reviews, input.reviewId());
            if (d.isEmpty()) {
                return ValidationResult.fail("review.notFound");
            }
            List<String> errors = new ArrayList<>();
            if (d.get().review().status() != ReviewStatus.PUBLISHED) {
                errors.add("review.notPublished");
            }
            String existing = d.get().review().reply();
            if (existing != null && !existing.isBlank()) {
                errors.add("review.alreadyReplied");
            }
            errors.addAll(ReplyRules.reviewReply(input.content()));
            return new ValidationResult(errors);
        }

        @Override
        public DryRunResult dryRun(ReplyInput input) {
            String content = input.content() == null ? "" : input.content().strip();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reviewId", input.reviewId());
            details.put("content", content);
            String summary = content.length() <= 80 ? content : content.substring(0, 80) + "…";
            return new DryRunResult("review:" + input.reviewId(), summary, details, null, null);
        }

        @Override
        public ReplyOutput execute(ReplyInput input, String idempotencyKey, long operatorId) {
            reviews.reply(SELF_SELLER, input.reviewId(), input.content().strip(), operatorId);
            return new ReplyOutput(input.reviewId());
        }

        @Override
        public Optional<RollbackHandle> rollbackHandle(ReplyOutput output) {
            return Optional.empty();
        }

        @Override
        public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
            throw new UnsupportedOperationException("public review replies cannot be rolled back");
        }
    }
}
