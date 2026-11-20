package com.yuanyuan.selection.application;

import com.yuanyuan.selection.domain.HitRules;
import com.yuanyuan.selection.domain.ReviewRules;
import com.yuanyuan.selection.infrastructure.ReviewRepository;
import com.yuanyuan.selection.infrastructure.ReviewRepository.DecisionFact;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ListedRow;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ReviewFact;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ReviewRow;
import com.yuanyuan.selection.infrastructure.ReviewRepository.SourceOutcome;
import com.yuanyuan.selection.infrastructure.ReviewRepository.StatsRow;
import com.yuanyuan.trade.api.ProductSalesQueryApi;
import com.yuanyuan.trade.api.ProductSalesQueryApi.OfferSales;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 命中率回填与月度汇总（平台 SPI 计划 X4 步骤 4；设计变更 platform-spi #664、#669）：上架满 30 天的选品商品、生成满 30 天的复盘卡片按
 * {@link HitRules} 回填结果（30 天销量只经 trade 的 {@link ProductSalesQueryApi}）；再重算最近 13 个月的 {@code sel_ai_stats}（AI 与人工并排）
 * 与各来源可信度 {@code sel_source_config.reliability}（近 6 个月由该来源支撑上架的商品 30 天达到预期的比例；一期只展示）。
 */
@Component
class HitRateService {

    private static final Logger log = LoggerFactory.getLogger(HitRateService.class);

    static final int BATCH = 200;
    static final int STATS_MONTHS = 13;
    static final int RELIABILITY_MONTHS = 6;
    static final String ALL = "ALL";

    private final ReviewRepository repo;
    private final ProductSalesQueryApi sales;
    private final ReviewCardService cards;
    private final SelectionSettings selection;
    private final TransactionTemplate tx;
    private final Clock clock;

    HitRateService(
            ReviewRepository repo,
            ProductSalesQueryApi sales,
            ReviewCardService cards,
            SelectionSettings selection,
            TransactionTemplate tx,
            Clock clock) {
        this.repo = repo;
        this.sales = sales;
        this.cards = cards;
        this.selection = selection;
        this.tx = tx;
        this.clock = clock;
    }

    /** 回填结果并重算汇总，返回本次回填的个数。 */
    int refresh() {
        Instant nowI = clock.instant();
        LocalDateTime now = LocalDateTime.ofInstant(nowI, ZoneOffset.UTC);
        LocalDateTime cutoff = now.minusDays(30);
        int n = 0;
        for (ListedRow l : repo.listingsAwaitingOutcome(cutoff, BATCH)) {
            Instant from = l.listedAt().toInstant(ZoneOffset.UTC);
            Optional<Long> units = units30(l.offerId(), from);
            if (units.isEmpty()) {
                continue;
            }
            repo.setListingOutcome(
                    l.listingId(),
                    HitRules.outcome(cards.expectation(l.expectationJson()).orElse(null), units.get()),
                    now);
            n++;
        }
        for (ReviewRow r : repo.reviewsAwaitingOutcome(cutoff, BATCH)) {
            Instant from = r.createdAt().toInstant(ZoneOffset.UTC);
            Optional<ListedRow> l = repo.listedById(r.listingId());
            if (l.isEmpty()) {
                continue;
            }
            String label;
            LocalDateTime delisted = l.get().delistedAt();
            if (delisted != null && delisted.isBefore(r.createdAt().plusDays(30))) {
                label = HitRules.DELISTED;
            } else {
                Optional<Long> units = units30(r.offerId(), from);
                if (units.isEmpty()) {
                    continue;
                }
                label = HitRules.outcome(
                        cards.expectation(l.get().expectationJson()).orElse(null), units.get());
            }
            repo.setReviewOutcome(r.id(), label, now);
            n++;
        }
        recompute(now);
        return n;
    }

    private Optional<Long> units30(long offerId, Instant from) {
        try {
            Map<Long, OfferSales> m = sales.salesByOffer(List.of(offerId), from, from.plus(Duration.ofDays(30)));
            return Optional.of(m.containsKey(offerId) ? m.get(offerId).units() : 0L);
        } catch (RuntimeException e) {
            log.warn(
                    "hit-rate sales unavailable offer={} error={}",
                    offerId,
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** 重算最近 13 个月的月度汇总与来源可信度。 */
    void recompute(LocalDateTime now) {
        LocalDate today = selection.today();
        YearMonth first = YearMonth.from(today).minusMonths(STATS_MONTHS - 1L);
        LocalDate since = first.atDay(1);
        Map<String, Acc> acc = new TreeMap<>();
        for (DecisionFact d : repo.decisionFacts(since)) {
            String month = YearMonth.from(d.bizDate()).toString();
            boolean adopted = HitRules.listingAdopted(d.aiRecommendation(), d.decision());
            Optional<Boolean> aiHit = "LIST".equals(d.decision())
                    ? HitRules.aiListingHit(d.aiRecommendation(), d.outcomeLabel())
                    : Optional.empty();
            Optional<Boolean> humanHit = "LIST".equals(d.decision()) && HitRules.evaluable(d.outcomeLabel())
                    ? Optional.of(HitRules.MET.equals(d.outcomeLabel()))
                    : Optional.empty();
            for (String rec : List.of(d.aiRecommendation(), ALL)) {
                acc.computeIfAbsent(month + "|LISTING|" + rec, k -> new Acc()).add(true, adopted, aiHit, humanHit);
            }
        }
        for (ReviewFact r : repo.reviewFacts(since)) {
            String month = YearMonth.from(r.bizDate()).toString();
            boolean acted = r.humanAction() != null;
            boolean adopted = "ADOPTED".equals(r.humanAction());
            Optional<Boolean> aiHit = HitRules.aiReviewHit(r.aiRecommendation(), r.outcomeLabel());
            Optional<Boolean> humanHit = HitRules.humanReviewHit(r.outcomeLabel());
            for (String rec : List.of(r.aiRecommendation(), ALL)) {
                acc.computeIfAbsent(month + "|REVIEW|" + rec, k -> new Acc()).add(acted, adopted, aiHit, humanHit);
            }
        }
        List<StatsRow> rows = new ArrayList<>();
        acc.forEach((k, a) -> {
            String[] p = k.split("\\|");
            rows.add(new StatsRow(
                    p[0], p[1], p[2], a.total, a.acted, a.adopted, a.aiEval, a.aiHits, a.humanEval, a.humanHits));
        });
        LocalDate relSince =
                YearMonth.from(today).minusMonths(RELIABILITY_MONTHS - 1L).atDay(1);
        List<SourceOutcome> sources = repo.sourceOutcomes(relSince);
        tx.executeWithoutResult(s -> {
            repo.replaceStats(first.toString(), rows, now);
            for (SourceOutcome o : sources) {
                repo.updateReliability(
                        o.sourceCode(),
                        o.evaluated() == 0
                                ? null
                                : BigDecimal.valueOf(o.met())
                                        .divide(BigDecimal.valueOf(o.evaluated()), 4, RoundingMode.HALF_UP),
                        now);
            }
        });
    }

    /** 比率（四位小数）；分母为 0 为空。 */
    static BigDecimal ratio(int n, int d) {
        return d == 0 ? null : ReviewRules.rate(n, d);
    }

    private static final class Acc {
        int total;
        int acted;
        int adopted;
        int aiEval;
        int aiHits;
        int humanEval;
        int humanHits;

        void add(boolean isActed, boolean isAdopted, Optional<Boolean> ai, Optional<Boolean> human) {
            total++;
            if (isActed) {
                acted++;
            }
            if (isAdopted) {
                adopted++;
            }
            ai.ifPresent(h -> {
                aiEval++;
                if (h) {
                    aiHits++;
                }
            });
            human.ifPresent(h -> {
                humanEval++;
                if (h) {
                    humanHits++;
                }
            });
        }
    }
}
