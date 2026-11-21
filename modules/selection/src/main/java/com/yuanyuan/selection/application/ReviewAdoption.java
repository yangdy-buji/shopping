package com.yuanyuan.selection.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ProductSubmissionApi;
import com.yuanyuan.product.api.ProductSubmissionApi.SuggestEditCommand;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.domain.ReviewRules;
import com.yuanyuan.selection.infrastructure.ReviewRepository;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ListedRow;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ReviewRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 复盘卡片「采纳」的检查与执行（平台 SPI 计划 X4 → AGW）：后台直接采纳（加推、调整）与 {@code listing.delist} 动作（采纳下架，经动作网关）共用。
 * 执行失败时卡片保持未处理（记失败原因），抛 {@code SEL_REVIEW_ACTION_FAILED} + details.reasonKey。
 */
@Component
public class ReviewAdoption {

    private static final Logger log = LoggerFactory.getLogger(ReviewAdoption.class);

    /** 采纳下架的动作编码。 */
    public static final String DELIST = "listing.delist";

    /**
     * 动作 {@code listing.delist} 的输入（只放内部 id 与说明）。
     *
     * @param operatorId 点「采纳」的员工（记为卡片的处理人；批准人记在动作记录上）
     */
    public record DelistRequest(long reviewId, String note, long operatorId) {}

    /** 复盘后改标题 / 主图的动作编码。 */
    public static final String RETITLE = ReviewSettings.RETITLE;

    /**
     * 动作 {@code listing.retitle} 的输入。
     *
     * @param title 新标题（空 = 用 AI 建议的标题）
     * @param mainImageUrl 新主图（只能是商品已有图片，可空）
     */
    public record RetitleRequest(long reviewId, String title, String mainImageUrl, String note, long operatorId) {}

    private final ReviewRepository repo;
    private final ReviewActionExecutor executor;
    private final ReviewSettings settings;
    private final ReviewMetricsAssembler assembler;
    private final ProductSubmissionApi submissions;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    ReviewAdoption(
            ReviewRepository repo,
            ReviewActionExecutor executor,
            ReviewSettings settings,
            ReviewMetricsAssembler assembler,
            ProductSubmissionApi submissions,
            Clock clock) {
        this.repo = repo;
        this.executor = executor;
        this.settings = settings;
        this.assembler = assembler;
        this.submissions = submissions;
        this.clock = clock;
    }

    /** 采纳调整的卡片：在 {@link #check} 之外须建议为 ADJUST、本商品近 7 天未到上限。 */
    public ReviewRow checkAdjust(long reviewId) {
        ReviewRow r = check(reviewId);
        if (!ReviewRules.ADJUST.equals(r.aiRecommendation())) {
            throw new BizException(SelectionError.SEL_REVIEW_NO_RECOMMENDATION);
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (repo.adjustmentsSince(r.listingId(), now.minusDays(7)) >= settings.adjustPerWeek()) {
            throw new BizException(SelectionError.SEL_REVIEW_ADJUST_LIMIT);
        }
        return r;
    }

    /** 采纳调整前的检查（与执行时同一套：标题、主图、至少改一项、每周次数）；不过抛 SEL_ 错误，不提交。 */
    public void preflightAdjust(long reviewId, String title, String mainImageUrl) {
        ReviewRow r = checkAdjust(reviewId);
        executor.adjustFields(
                r, listing(r), title, mainImageUrl, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    /** 调整的预期影响：productId、oldTitle / newTitle（新标题为空即用 AI 建议）、oldMainImage / newMainImage（不改为空）。 */
    public Map<String, String> adjustPreview(ReviewRow r, String title, String mainImageUrl) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        out.put("productId", String.valueOf(r.productId()));
        assembler.product(r.productId()).ifPresent(p -> {
            out.put("oldTitle", p.title());
            out.put("oldMainImage", p.mainImage());
        });
        String newTitle = title == null || title.isBlank() ? executor.aiTitle(r) : title.strip();
        if (newTitle != null) {
            out.put("newTitle", newTitle);
        }
        if (mainImageUrl != null && !mainImageUrl.isBlank()) {
            out.put("newMainImage", mainImageUrl);
        }
        return out;
    }

    /**
     * 撤销调整（{@code listing.retitle} 回滚）：再提一条修改建议恢复旧标题与旧主图（同样走商品审核）。商品当前标题已不是这次改成的（建议未通过或被人改过）时
     * 不覆盖，抛 AGT_ROLLBACK_CONFLICT。
     */
    public long revertAdjust(
            long reviewId, long productId, String oldTitle, String oldMainImage, String newTitle, long operatorId) {
        String current = assembler
                .product(productId)
                .map(ReviewMetricsAssembler.ProductFacts::title)
                .orElse(null);
        if (newTitle != null && !newTitle.equals(current)) {
            throw new BizException(com.yuanyuan.agent.api.AgentError.AGT_ROLLBACK_CONFLICT);
        }
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        if (oldTitle != null && newTitle != null) {
            fields.put("title", oldTitle);
        }
        if (oldMainImage != null) {
            fields.put("mainImage", oldMainImage);
        }
        if (fields.isEmpty()) {
            throw new BizException(com.yuanyuan.agent.api.AgentError.AGT_ROLLBACK_CONFLICT);
        }
        return submissions.suggestEdit(
                ReviewActionExecutor.SELLER_ID,
                new SuggestEditCommand(
                        "sel-review-revert:" + reviewId, productId, fields, java.util.List.of(), operatorId));
    }

    /** 卡片可以采纳（开关打开、未处理、有建议、上架实例在）；不过抛 SEL_ 错误。 */
    public ReviewRow check(long reviewId) {
        if (!settings.enabled()) {
            throw new BizException(SelectionError.SEL_REVIEW_DISABLED);
        }
        ReviewRow r = repo.review(reviewId).orElseThrow(() -> new BizException(SelectionError.SEL_REVIEW_NOT_FOUND));
        if (r.humanAction() != null) {
            throw new BizException(SelectionError.SEL_REVIEW_ALREADY_ACTED);
        }
        if (r.aiRecommendation() == null) {
            throw new BizException(SelectionError.SEL_REVIEW_NO_RECOMMENDATION);
        }
        repo.listedById(r.listingId()).orElseThrow(() -> new BizException(SelectionError.SEL_REVIEW_NOT_FOUND));
        return r;
    }

    /** 采纳下架的卡片：在 {@link #check} 之外须建议为 DELIST、实例未下架。 */
    public ReviewRow checkDelist(long reviewId) {
        ReviewRow r = check(reviewId);
        if (!ReviewRules.DELIST.equals(r.aiRecommendation())) {
            throw new BizException(SelectionError.SEL_REVIEW_NO_RECOMMENDATION);
        }
        ListedRow l = repo.listedById(r.listingId()).orElseThrow();
        if ("DELISTED".equals(l.status())) {
            throw new BizException(SelectionError.SEL_REVIEW_ALREADY_ACTED);
        }
        return r;
    }

    public ListedRow listing(ReviewRow r) {
        return repo.listedById(r.listingId()).orElseThrow(() -> new BizException(SelectionError.SEL_REVIEW_NOT_FOUND));
    }

    /**
     * 执行建议并把卡片记为 ADOPTED（与 X4 的人工确认即执行同一段逻辑）。
     *
     * @return 写进 action_result 的 JSON
     */
    public ObjectNode adopt(long reviewId, String note, String title, String mainImageUrl, long operatorId) {
        ReviewRow r = check(reviewId);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        ListedRow l = listing(r);
        ReviewActionExecutor.Outcome out;
        try {
            out = executor.execute(r, l, title, mainImageUrl, operatorId, now);
        } catch (BizException e) {
            if (e.code().equals(SelectionError.SEL_REVIEW_ADJUST_INVALID.code())
                    || e.code().equals(SelectionError.SEL_REVIEW_ADJUST_LIMIT.code())) {
                throw e;
            }
            String reason = e.code().equals(SelectionError.SEL_REVIEW_ACTION_FAILED.code())
                    ? String.valueOf(e.details().getOrDefault("reasonKey", e.code()))
                    : e.code();
            log.warn("review action failed review={} reason={}", r.id(), reason);
            fail(r, reason, now);
            throw new BizException(SelectionError.SEL_REVIEW_ACTION_FAILED).withDetails(Map.of("reasonKey", reason));
        } catch (RuntimeException e) {
            log.warn(
                    "review action failed review={} error={}",
                    r.id(),
                    e.getClass().getSimpleName(),
                    e);
            fail(r, "UNAVAILABLE", now);
            throw new BizException(SelectionError.SEL_REVIEW_ACTION_FAILED)
                    .withDetails(Map.of("reasonKey", "UNAVAILABLE"));
        }
        int version = repo.review(r.id()).map(ReviewRow::version).orElse(r.version());
        if (!repo.markActed(
                r.id(), version, "ADOPTED", out.actionStatus(), out.result().toString(), note, operatorId, now)) {
            throw new BizException(SelectionError.SEL_REVIEW_ALREADY_ACTED);
        }
        return out.result();
    }

    /** 撤销采纳下架：实例回到 LISTED（offer 的重新上架由调用方做）。 */
    public void relist(long listingId) {
        repo.markRelisted(listingId, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    private void fail(ReviewRow r, String reason, LocalDateTime now) {
        ObjectNode res = json.createObjectNode();
        res.put("recommendation", r.aiRecommendation());
        res.put("reasonKey", reason);
        res.put("failedAt", now.toInstant(ZoneOffset.UTC).toString());
        repo.recordActionFailure(r.id(), res.toString(), now);
    }
}
