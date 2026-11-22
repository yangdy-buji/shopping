package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.ContentGuardApi;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckRequest;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckResult;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.common.BizException;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi.PostView;
import com.yuanyuan.growth.api.PostDraftApi;
import com.yuanyuan.growth.api.PostDraftApi.CreatePostDraftCommand;
import com.yuanyuan.growth.api.PostDraftApi.VariantTarget;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductSubmissionApi;
import com.yuanyuan.product.api.ProductSubmissionApi.SuggestEditCommand;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.domain.ReviewRules;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.ReviewRepository;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ReviewRow;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 复盘采纳后的执行（平台 SPI 计划 X4 步骤 3；设计变更 platform-spi #667、#668）。动作网关（N2）未合并：人在后台确认即执行，护栏在这里校验
 * （N2 合并后 {@code listing.retitle}、{@code listing.delist} 两个 L1 动作复用）：
 *
 * <ul>
 *   <li>BOOST：{@link PostDraftApi#createDraft}（{@code source = SELECTION_REVIEW}，{@code requestId = review:<卡片 id>} 幂等，带趋势主题与证据摘要，
 *       目标平台取 sys_config {@code selection.review.boost-platforms}）→ 一条帖子草稿；提高库存上限只给链接（以后的动作）。
 *   <li>ADJUST：改标题 / 主图 = 商品修改建议 {@link ProductSubmissionApi#suggestEdit}（走商品审核，不绕过；提交人为运营），标题先过内容红线；
 *       每个商品每 7 天最多 {@code selection.review.retitle-per-week} 次；回滚句柄 = 旧标题与旧主图。改价链接到价格页（跟价在 AI1）。
 *   <li>DELIST：{@link OfferSellerApi#offShelf}（现有下架流程：已付款未发货订单照常履约，发 OfferChanged(OFF_SHELF)，G4 据此暂停排期帖）；
 *       回滚 = onShelf。实例标为 DELISTED，不再生成卡片。
 *   <li>KEEP / WATCH：只记录。
 * </ul>
 */
@Component
class ReviewActionExecutor {

    private static final Logger log = LoggerFactory.getLogger(ReviewActionExecutor.class);

    static final long SELLER_ID = 1L;
    static final int MAX_TITLE = 200;

    /** 执行结果：成功时 result 为写进 action_result 的 JSON。 */
    record Outcome(String actionStatus, ObjectNode result) {}

    private final PostDraftApi posts;
    private final ProductSubmissionApi submissions;
    private final OfferSellerApi offers;
    private final ContentGuardApi guard;
    private final ReviewRepository repo;
    private final PipelineRepository pipeline;
    private final ReviewMetricsAssembler assembler;
    private final ReviewSettings settings;
    private final JsonMapper json = JsonMapper.builder().build();

    ReviewActionExecutor(
            PostDraftApi posts,
            ProductSubmissionApi submissions,
            OfferSellerApi offers,
            ContentGuardApi guard,
            ReviewRepository repo,
            PipelineRepository pipeline,
            ReviewMetricsAssembler assembler,
            ReviewSettings settings) {
        this.posts = posts;
        this.submissions = submissions;
        this.offers = offers;
        this.guard = guard;
        this.repo = repo;
        this.pipeline = pipeline;
        this.assembler = assembler;
        this.settings = settings;
    }

    Outcome execute(
            ReviewRow r,
            ReviewRepository.ListedRow l,
            String title,
            String mainImageUrl,
            long operatorId,
            LocalDateTime now) {
        String rec = r.aiRecommendation();
        ObjectNode out = json.createObjectNode();
        out.put("recommendation", rec);
        switch (rec) {
            case ReviewRules.BOOST -> {
                PostView post = posts.createDraft(new CreatePostDraftCommand(
                        "review:" + r.id(),
                        pipeline.topic(l.topicId())
                                .map(PipelineRepository.TopicRow::name)
                                .orElse(r.period() + " review"),
                        null,
                        l.topicId(),
                        evidence(r),
                        List.of(r.productId()),
                        targets(),
                        true,
                        PostDraftApi.SOURCE_SELECTION_REVIEW,
                        operatorId));
                out.put("postId", String.valueOf(post.postId()));
                out.put("postStatus", String.valueOf(post.status()));
                return new Outcome("DONE", out);
            }
            case ReviewRules.ADJUST -> {
                return new Outcome("DONE", adjust(r, l, title, mainImageUrl, operatorId, now, out));
            }
            case ReviewRules.DELIST -> {
                BatchResult b = offers.offShelf(SELLER_ID, List.of(r.offerId()), "SELECTION_REVIEW");
                String failed = b.failed().get(r.offerId());
                if (failed != null && !ProductError.PRODUCT_ILLEGAL_STATE.name().equals(failed)) {
                    throw new BizException(SelectionError.SEL_REVIEW_ACTION_FAILED)
                            .withDetails(Map.of("reasonKey", failed));
                }
                repo.markDelisted(l.listingId(), now);
                out.put("offerId", String.valueOf(r.offerId()));
                out.put("alreadyOff", failed != null);
                out.put("rollback", "onShelf");
                return new Outcome("DONE", out);
            }
            default -> {
                return new Outcome("RECORDED", out);
            }
        }
    }

    private ObjectNode adjust(
            ReviewRow r,
            ReviewRepository.ListedRow l,
            String title,
            String mainImageUrl,
            long operatorId,
            LocalDateTime now,
            ObjectNode out) {
        ReviewMetricsAssembler.ProductFacts p = product(r);
        Map<String, Object> fields = adjustFields(r, l, title, mainImageUrl, now);
        long changeId = submissions.suggestEdit(
                SELLER_ID,
                new SuggestEditCommand("sel-review:" + r.id(), r.productId(), fields, List.of(), operatorId));
        out.put("submissionId", String.valueOf(changeId));
        ObjectNode changed = out.putObject("changed");
        fields.forEach((k, v) -> changed.put(k, String.valueOf(v)));
        ObjectNode rollback = out.putObject("rollback");
        rollback.put("title", p.title());
        rollback.put("mainImage", p.mainImage());
        log.info("review adjust submitted review={} fields={}", r.id(), fields.keySet());
        return out;
    }

    private ReviewMetricsAssembler.ProductFacts product(ReviewRow r) {
        return assembler
                .product(r.productId())
                .orElseThrow(() -> new BizException(SelectionError.SEL_REVIEW_ACTION_FAILED)
                        .withDetails(Map.of("reasonKey", "PRODUCT_NOT_FOUND")));
    }

    /**
     * 调整要改的字段与全部检查（标题长度与红线、主图只能选商品已有图片、至少改一项、本商品近 7 天次数），不提交（AGW：采纳时先查一次再提交到网关，批准执行时再查）。
     */
    Map<String, Object> adjustFields(
            ReviewRow r, ReviewRepository.ListedRow l, String title, String mainImageUrl, LocalDateTime now) {
        ReviewMetricsAssembler.ProductFacts p = product(r);
        String newTitle = title == null || title.isBlank() ? aiTitle(r) : title.strip();
        Map<String, Object> fields = new LinkedHashMap<>();
        if (newTitle != null && !newTitle.isBlank() && !newTitle.equals(p.title())) {
            if (newTitle.length() > MAX_TITLE) {
                throw new BizException(SelectionError.SEL_REVIEW_ADJUST_INVALID);
            }
            ContentCheckResult check =
                    guard.check(new ContentCheckRequest(newTitle, LicenseScope.SITE, List.of(), "en"));
            if (!check.passed()) {
                throw new BizException(SelectionError.SEL_REVIEW_ACTION_FAILED)
                        .withDetails(Map.of(
                                "reasonKey",
                                "SEL_LISTING_CONTENT_BLOCKED",
                                "violations",
                                check.violations().stream()
                                        .map(ContentGuardApi.Violation::code)
                                        .distinct()
                                        .toList()));
            }
            fields.put("title", newTitle);
        }
        if (mainImageUrl != null && !mainImageUrl.isBlank() && !Objects.equals(mainImageUrl, p.mainImage())) {
            if (!p.images().contains(mainImageUrl)) {
                throw new BizException(SelectionError.SEL_REVIEW_ADJUST_INVALID);
            }
            fields.put("mainImage", mainImageUrl);
        }
        if (fields.isEmpty()) {
            throw new BizException(SelectionError.SEL_REVIEW_ADJUST_INVALID);
        }
        if (repo.adjustmentsSince(l.listingId(), now.minusDays(7)) >= settings.adjustPerWeek()) {
            throw new BizException(SelectionError.SEL_REVIEW_ADJUST_LIMIT);
        }
        return fields;
    }

    String aiTitle(ReviewRow r) {
        if (r.aiOutputJson() == null) {
            return null;
        }
        try {
            JsonNode n = json.readTree(r.aiOutputJson()).path("adjustments").path("title");
            return n.isString() ? n.asString().strip() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 帖子草稿的趋势证据摘要：周期、对比结果与 AI 理由（不含个人信息与内部 id，≤ 2000 字）。 */
    private String evidence(ReviewRow r) {
        StringBuilder sb = new StringBuilder("Selection review ")
                .append(r.period())
                .append(": ")
                .append(r.verdict())
                .append('.');
        if (r.aiOutputJson() != null) {
            try {
                for (JsonNode reason : json.readTree(r.aiOutputJson()).path("reasons")) {
                    sb.append(' ').append(reason.asString());
                }
            } catch (RuntimeException e) {
                // 理由缺失不影响草稿
            }
        }
        return sb.length() > 2000 ? sb.substring(0, 2000) : sb.toString();
    }

    private List<VariantTarget> targets() {
        List<VariantTarget> out = settings.boostPlatforms().stream()
                .map(Platform::parse)
                .filter(Objects::nonNull)
                .distinct()
                .map(p -> new VariantTarget(p, null))
                .toList();
        return out.isEmpty() ? List.of(new VariantTarget(Platform.PINTEREST, null)) : out;
    }
}
