package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.agent.application.skills.SkillRunner;
import com.yuanyuan.agent.application.skills.SkillRunner.Outcome;
import com.yuanyuan.agent.application.skills.TriggerSubmitter;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.domain.SkillOutputCheck.Facts;
import com.yuanyuan.agent.domain.ToolOutputRedactor;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ListenerExecutors;
import com.yuanyuan.events.product.ReviewPublished;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewStatus;
import com.yuanyuan.product.api.CustomerReviewModerationApi;
import com.yuanyuan.product.api.CustomerReviewModerationApi.AdminReviewDetail;
import com.yuanyuan.product.api.CustomerReviewModerationApi.AdminReviewView;
import com.yuanyuan.product.api.CustomerReviewModerationApi.ModerationTaskView;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 评价类触发（平台 SPI 计划 AI1 步骤 4；AI 自动化页「角色 → 客服：新评价」）。
 *
 * <ul>
 *   <li><b>审核</b>：商品模块没有「新评价待审」事件，改为定时扫待审队列（{@link #scanModeration}，worker 任务 {@code agent.review-moderate-scan}，
 *       platform-spi #562）：只看待审核、无待审图片、系统规则未命中、无举报的评价；AI 判可以发布才提交 {@code review.moderate}（L1），其余转人
 *       （不生成动作，评价照常在审核队列）。星级不交给模型（审核标准与星级无关）；
 *   <li><b>回复</b>：订阅 {@link ReviewPublished}，星级不高于 sys_config {@code agent.review-reply.max-rating}（缺省 3，主流做法是优先回复差评与中评）、
 *       还没有商家回复的，起草回复并提交 {@code review.reply}（L1）。
 * </ul>
 *
 * 评价正文是外部文本：掩码后交给模型、提交一律 {@code taintedInput = true}。幂等键 {@code review.moderate:<评价 id>} / {@code review.reply:<评价 id>}。
 */
@Component
public class ReviewTriggers {

    static final String MAX_RATING_KEY = "agent.review-reply.max-rating";
    static final int SCAN_PAGE = 50;
    /** 一轮最多翻的页数：前面的评价都在等人工时，后面的也要轮得到（变更 iteration-5 #819）。 */
    static final int MAX_PAGES = 10;

    private static final Logger log = LoggerFactory.getLogger(ReviewTriggers.class);

    private final CustomerReviewModerationApi reviews;
    private final SkillRunner runner;
    private final TriggerSubmitter submitter;
    private final SysConfig config;
    private final ScanMemo memo;

    ReviewTriggers(
            CustomerReviewModerationApi reviews,
            SkillRunner runner,
            TriggerSubmitter submitter,
            SysConfig config,
            ScanMemo memo) {
        this.memo = memo;
        this.reviews = reviews;
        this.runner = runner;
        this.submitter = submitter;
        this.config = config;
    }

    /**
     * 扫一轮待审队列（先到先审，最多 {@link #MAX_PAGES} 页），返回提交的条数。
     * 已提交过、或模型已判定不提交的评价不再调模型（{@link ScanMemo}）；一轮的模型调用次数有上限，剩下的留给下一轮。
     */
    public int scanModeration() {
        if (!runner.enabled(AgentSkill.REVIEW_MODERATE) || !submitter.gatewayOn()) {
            runner.count(AgentSkill.REVIEW_MODERATE, "disabled");
            return 0;
        }
        int submitted = 0;
        BizContext biz = TriggerSubmitter.biz(null);
        ScanMemo.Round round = memo.round();
        for (int page = 1; page <= MAX_PAGES; page++) {
            List<ModerationTaskView> tasks =
                    reviews.queue(new PageQuery(page, SCAN_PAGE)).items();
            for (ModerationTaskView t : tasks) {
                if (t.status() != ReviewStatus.PENDING
                        || t.pendingMediaCount() > 0
                        || t.reportCount() > 0
                        || (t.ruleCodes() != null && !t.ruleCodes().isEmpty())) {
                    continue;
                }
                String key = "review.moderate:" + t.reviewId();
                if (submitter.alreadySubmitted(key) || memo.settled(key)) {
                    continue;
                }
                if (!round.take()) {
                    return submitted;
                }
                try {
                    if (moderate(t, biz, key)) {
                        submitted++;
                    }
                } catch (RuntimeException e) {
                    memo.failed(key, AgentSkill.REVIEW_MODERATE);
                    runner.count(AgentSkill.REVIEW_MODERATE, "error");
                    log.warn(
                            "review moderation trigger failed for {}: {}",
                            t.reviewId(),
                            e.getClass().getSimpleName());
                }
            }
            if (tasks.size() < SCAN_PAGE) {
                break;
            }
        }
        return submitted;
    }

    private boolean moderate(ModerationTaskView t, BizContext biz, String key) {
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("productTitle", t.title() == null ? "" : t.title());
        vars.put("reviewText", text(t.content()));
        vars.put("ruleHits", "none");
        Optional<Outcome> o = runner.run(AgentSkill.REVIEW_MODERATE, biz, vars, Facts.none());
        if (o.isEmpty()) {
            memo.failed(key, AgentSkill.REVIEW_MODERATE);
            return false;
        }
        if (!o.get().result().actionable()) {
            // 模型判转人工：记下来，下一轮不再为它调模型
            memo.noAction(key, AgentSkill.REVIEW_MODERATE);
            return false;
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("reviewId", t.reviewId());
        input.put("note", o.get().result().text("note"));
        return submitter
                .submit(
                        AgentSkill.REVIEW_MODERATE,
                        "review.moderate",
                        biz,
                        input,
                        o.get().result().text("note"),
                        o.get().callId(),
                        key,
                        true)
                .isPresent();
    }

    @Async(ListenerExecutors.SLOW)
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ReviewPublished e) {
        try {
            reply(e.reviewId(), TriggerSubmitter.biz(e.bizCode()));
        } catch (RuntimeException ex) {
            runner.count(AgentSkill.REVIEW_REPLY, "error");
            log.warn(
                    "review reply trigger failed for {}: {}",
                    e.reviewId(),
                    ex.getClass().getSimpleName());
        }
    }

    /** 起草一条评价回复（测试入口也用它）；返回是否提交。 */
    public boolean reply(long reviewId, BizContext biz) {
        if (!runner.enabled(AgentSkill.REVIEW_REPLY) || !submitter.gatewayOn()) {
            runner.count(AgentSkill.REVIEW_REPLY, "disabled");
            return false;
        }
        String key = "review.reply:" + reviewId;
        if (submitter.alreadySubmitted(key)) {
            return false;
        }
        AdminReviewDetail d;
        try {
            d = reviews.detail(reviewId);
        } catch (BizException e) {
            return false;
        }
        AdminReviewView r = d.review();
        int maxRating = config.getInt(MAX_RATING_KEY, 3);
        if (r.status() != ReviewStatus.PUBLISHED
                || (r.reply() != null && !r.reply().isBlank())
                || r.rating() == null
                || r.rating() > maxRating) {
            return false;
        }
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("productTitle", r.title() == null ? "" : r.title());
        vars.put("rating", String.valueOf(r.rating()));
        vars.put("reviewText", text(r.content()));
        Optional<Outcome> o = runner.run(AgentSkill.REVIEW_REPLY, biz, vars, Facts.none());
        if (o.isEmpty() || !o.get().result().actionable()) {
            return false;
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("reviewId", reviewId);
        input.put("content", o.get().result().text("reply").strip());
        return submitter
                .submit(
                        AgentSkill.REVIEW_REPLY,
                        "review.reply",
                        biz,
                        input,
                        null,
                        o.get().callId(),
                        key,
                        true)
                .isPresent();
    }

    /** 正文掩码（邮箱、电话、卡号、街道地址）后交给模型；空正文给 "(no text)"。 */
    static String text(String content) {
        String masked = ToolOutputRedactor.maskFreeText(content, List.of());
        return masked == null || masked.isBlank() ? "(no text)" : masked;
    }
}
