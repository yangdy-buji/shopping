package com.yuanyuan.selection.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.api.SelectionReviewApi;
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
    private final ReviewActionExecutor executor;
    private final HitRateService hitRates;
    private final ReviewMetricsAssembler assembler;
    private final ReviewSettings settings;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    SelectionReviewService(
            ReviewRepository repo,
            ReviewCardService cards,
            ReviewActionExecutor executor,
            HitRateService hitRates,
            ReviewMetricsAssembler assembler,
            ReviewSettings settings,
            Clock clock) {
        this.repo = repo;
        this.cards = cards;
        this.executor = executor;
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
        ListedRow l =
                repo.listedById(r.listingId()).orElseThrow(() -> new BizException(SelectionError.SEL_REVIEW_NOT_FOUND));
        ReviewActionExecutor.Outcome out;
        try {
            out = executor.execute(r, l, cmd.title(), cmd.mainImageUrl(), cmd.operatorId(), now);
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
                r.id(), version, "ADOPTED", out.actionStatus(), out.result().toString(), note, cmd.operatorId(), now)) {
            throw new BizException(SelectionError.SEL_REVIEW_ALREADY_ACTED);
        }
        return review(r.id());
    }

    private void fail(ReviewRow r, String reason, LocalDateTime now) {
        ObjectNode res = json.createObjectNode();
        res.put("recommendation", r.aiRecommendation());
        res.put("reasonKey", reason);
        res.put("failedAt", now.toInstant(ZoneOffset.UTC).toString());
        repo.recordActionFailure(r.id(), res.toString(), now);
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
                utc(r.createdAt()));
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
