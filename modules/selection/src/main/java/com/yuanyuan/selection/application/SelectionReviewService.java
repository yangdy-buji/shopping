package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.api.SelectionReviewApi;
import com.yuanyuan.selection.domain.ReviewRules;
import com.yuanyuan.selection.infrastructure.ReviewRepository;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ListedRow;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ReviewRow;
import com.yuanyuan.selection.infrastructure.ReviewRepository.StatsRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** {@link SelectionReviewApi} 的实现（平台 SPI 计划 X4）：卡片查询、采纳与执行、采纳率与命中率。 */
@Service
class SelectionReviewService implements SelectionReviewApi {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SelectionReviewService.class);

    static final int MAX_LIMIT = 200;

    private final ReviewRepository repo;
    private final ReviewCardService cards;
    private final ReviewAdoption adoption;
    private final GatewayLink gateway;
    private final HitRateService hitRates;
    private final ReviewMetricsAssembler assembler;
    private final ReviewSettings settings;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    SelectionReviewService(
            ReviewRepository repo,
            ReviewCardService cards,
            ReviewAdoption adoption,
            GatewayLink gateway,
            HitRateService hitRates,
            ReviewMetricsAssembler assembler,
            ReviewSettings settings,
            Clock clock) {
        this.repo = repo;
        this.cards = cards;
        this.adoption = adoption;
        this.gateway = gateway;
        this.hitRates = hitRates;
        this.assembler = assembler;
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    public boolean enabled() {
        return settings.enabled();
    }

    @Override
    public List<ReviewView> reviews(String status, int limit) {
        String s = status == null ? PENDING : status.strip().toUpperCase();
        return repo.reviews(s, Math.max(1, Math.min(MAX_LIMIT, limit))).stream()
                .map(r -> view(r, false))
                .toList();
    }

    @Override
    public ReviewView review(long reviewId) {
        return view(load(reviewId), true);
    }

    /**
     * 处理运营对复盘卡片的决定：功能关闭抛 SEL_REVIEW_DISABLED，已处理过抛 SEL_REVIEW_ALREADY_ACTED，备注截到 500 字。
     * 不采纳时按版本条件记 DECLINED（更新 0 行同样抛 SEL_REVIEW_ALREADY_ACTED）；采纳而卡片没有 AI 建议抛 SEL_REVIEW_NO_RECOMMENDATION。
     * 采纳下架或调整先做执行前检查，再经动作网关提交 listing.delist / listing.retitle（已有待处理的不重复提交，被拒抛 SEL_REVIEW_ACTION_FAILED），批准后才执行；
     * 其余建议直接经 ReviewAdoption.adopt 执行。返回处理后的卡片。
     */
    @Override
    public ReviewView act(ActCommand cmd) {
        if (!settings.enabled()) {
            throw new BizException(SelectionError.SEL_REVIEW_DISABLED);
        }
        ReviewRow r = load(cmd.reviewId());
        if (r.humanAction() != null) {
            throw new BizException(SelectionError.SEL_REVIEW_ALREADY_ACTED);
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        String note = cmd.note() == null || cmd.note().isBlank()
                ? null
                : cmd.note()
                        .strip()
                        .substring(0, Math.min(500, cmd.note().strip().length()));
        if (!cmd.adopt()) {
            ObjectNode res = json.createObjectNode();
            res.put("recommendation", r.aiRecommendation());
            if (!repo.markActed(
                    r.id(), r.version(), "DECLINED", "RECORDED", res.toString(), note, cmd.operatorId(), now)) {
                throw new BizException(SelectionError.SEL_REVIEW_ALREADY_ACTED);
            }
            return review(r.id());
        }
        if (r.aiRecommendation() == null) {
            throw new BizException(SelectionError.SEL_REVIEW_NO_RECOMMENDATION);
        }
        if (ReviewRules.DELIST.equals(r.aiRecommendation())) {
            // 采纳下架经动作网关（AGW）：L1 进「待我处理」，批准后才下架；网关关闭时 AGT_GATEWAY_DISABLED，不绕过网关
            adoption.checkDelist(r.id());
            if (gateway.pending(ReviewAdoption.DELIST, DecisionTargets.review(r.id()))
                    .isEmpty()) {
                ActionSubmitResult res = gateway.submit(
                        ReviewAdoption.DELIST,
                        DecisionTargets.review(r.id()),
                        new ReviewAdoption.DelistRequest(r.id(), note, cmd.operatorId()),
                        cmd.operatorId());
                if ("REJECTED".equals(res.status())) {
                    throw new BizException(SelectionError.SEL_REVIEW_ACTION_FAILED)
                            .withDetails(Map.of(
                                    "reasonKey",
                                    res.errors().isEmpty() ? "" : res.errors().getFirst()));
                }
            }
            return review(r.id());
        }
        if (ReviewRules.ADJUST.equals(r.aiRecommendation())) {
            // 采纳调整经动作网关（AGW，用户 2026-11-21 决定）：先按执行时的检查查一次（不合法直接提示），再提交 listing.retitle（L1）；批准后才提修改建议
            adoption.preflightAdjust(r.id(), cmd.title(), cmd.mainImageUrl());
            if (pendingRetitle(r) == null) {
                ActionSubmitResult res = gateway.submit(
                        ReviewAdoption.RETITLE,
                        DecisionTargets.review(r.id()),
                        new ReviewAdoption.RetitleRequest(
                                r.id(), cmd.title(), cmd.mainImageUrl(), note, cmd.operatorId()),
                        cmd.operatorId());
                if ("REJECTED".equals(res.status())) {
                    throw new BizException(SelectionError.SEL_REVIEW_ACTION_FAILED)
                            .withDetails(Map.of(
                                    "reasonKey",
                                    res.errors().isEmpty() ? "" : res.errors().getFirst()));
                }
            }
            return review(r.id());
        }
        adoption.adopt(r.id(), note, cmd.title(), cmd.mainImageUrl(), cmd.operatorId());
        return review(r.id());
    }

    @Override
    public AiStatsView aiStats(int months) {
        int m = Math.max(1, Math.min(13, months));
        String from = YearMonth.now(clock.withZone(SelectionSettings.BUSINESS_ZONE))
                .minusMonths(m - 1L)
                .toString();
        List<MonthStats> out = new ArrayList<>();
        for (StatsRow s : repo.stats(from)) {
            out.add(new MonthStats(
                    s.month(),
                    s.kind(),
                    s.recommendation(),
                    s.total(),
                    s.acted(),
                    s.adopted(),
                    HitRateService.ratio(s.adopted(), s.acted()),
                    s.aiEvaluated(),
                    s.aiHits(),
                    HitRateService.ratio(s.aiHits(), s.aiEvaluated()),
                    s.humanEvaluated(),
                    s.humanHits(),
                    HitRateService.ratio(s.humanHits(), s.humanEvaluated())));
        }
        LocalDateTime relSince = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        List<SourceReliability> sources = new ArrayList<>();
        for (ReviewRepository.SourceOutcome o :
                repo.sourceOutcomes(relSince.toLocalDate().minusMonths(HitRateService.RELIABILITY_MONTHS))) {
            sources.add(new SourceReliability(
                    o.sourceCode(), o.evaluated(), o.met(), HitRateService.ratio(o.met(), o.evaluated())));
        }
        return new AiStatsView(settings.enabled(), out, sources);
    }

    @Override
    public int generateDue() {
        return cards.generateDue();
    }

    @Override
    public int refreshHitRates() {
        return settings.enabled() ? hitRates.refresh() : 0;
    }

    private ReviewRow load(long id) {
        return repo.review(id).orElseThrow(() -> new BizException(SelectionError.SEL_REVIEW_NOT_FOUND));
    }

    /** @param withImages 详情才取商品图片（列表不逐个查商品） */
    private ReviewView view(ReviewRow r, boolean withImages) {
        Optional<ListedRow> l = repo.listedById(r.listingId());
        String title = l.map(x -> text(x.contentJson(), "title")).orElse(null);
        String image = l.map(x -> firstImage(x.contentJson())).orElse(null);
        List<String> images = List.of();
        if (withImages) {
            Optional<ReviewMetricsAssembler.ProductFacts> p = assembler.product(r.productId());
            if (p.isPresent()) {
                title = p.get().title() == null ? title : p.get().title();
                image = p.get().mainImage() == null ? image : p.get().mainImage();
                images = p.get().images();
            }
        }
        JsonNode ai = parse(r.aiOutputJson());
        List<String> reasons = new ArrayList<>();
        Adjustments adj = null;
        if (ai != null) {
            ai.path("reasons").forEach(n -> reasons.add(n.asString()));
            JsonNode a = ai.path("adjustments");
            if (a.isObject()) {
                adj = new Adjustments(
                        blankToNull(a.path("title").asString("")),
                        blankToNull(a.path("imageHint").asString("")),
                        blankToNull(a.path("priceHint").asString("")));
            }
        }
        List<String> conditions = new ArrayList<>();
        JsonNode c = parse(r.delistConditionsJson());
        if (c != null) {
            c.forEach(n -> conditions.add(n.asString()));
        }
        return new ReviewView(
                r.id(),
                r.listingId(),
                r.decisionId(),
                r.offerId(),
                r.productId(),
                title,
                image,
                r.period(),
                r.periodDays(),
                utc(r.windowFrom()),
                utc(r.windowTo()),
                r.bizDate(),
                r.metricsJson(),
                r.verdict(),
                r.aiStatus(),
                r.aiRecommendation(),
                r.aiRaw(),
                r.guardCode(),
                conditions,
                reasons,
                adj,
                r.humanAction(),
                r.actionStatus(),
                r.actionResultJson(),
                r.actionNote(),
                r.actedBy(),
                utc(r.actedAt()),
                r.outcomeLabel(),
                images,
                utc(r.createdAt()),
                pendingDelist(r));
    }

    private Long pendingDelist(ReviewRow r) {
        if (r.humanAction() != null) {
            return null;
        }
        if (ReviewRules.ADJUST.equals(r.aiRecommendation())) {
            return pendingRetitle(r);
        }
        if (!ReviewRules.DELIST.equals(r.aiRecommendation())) {
            return null;
        }
        return gateway.pending(ReviewAdoption.DELIST, DecisionTargets.review(r.id()))
                .map(InboxApi.InboxItemView::id)
                .orElse(null);
    }

    /** listing.retitle 的对象是商品（每周限额按商品计），按输入里的卡片 id 找到本卡片的条目。 */
    private Long pendingRetitle(ReviewRow r) {
        return gateway.pendingAll(ReviewAdoption.RETITLE, DecisionTargets.product(r.productId())).stream()
                .filter(i ->
                        i.inputJson() != null && i.inputJson().replace(" ", "").contains("\"reviewId\":" + r.id()))
                .map(InboxApi.InboxItemView::id)
                .findFirst()
                .orElse(null);
    }

    private static Instant utc(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private JsonNode parse(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return json.readTree(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String text(String s, String field) {
        JsonNode n = parse(s);
        return n == null || !n.path(field).isString() ? null : n.path(field).asString();
    }

    private String firstImage(String s) {
        JsonNode n = parse(s);
        if (n == null) {
            return null;
        }
        JsonNode imgs = n.path("imageUrls");
        return imgs.isArray() && !imgs.isEmpty() ? imgs.get(0).asString() : null;
    }
}
