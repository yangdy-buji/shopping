package com.yuanyuan.product.application.price;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.product.application.price.PricedOfferLookup.PricedOffer;
import com.yuanyuan.product.domain.price.DailyPriceCalculator;
import com.yuanyuan.product.domain.price.DailyPriceCalculator.DailyPrice;
import com.yuanyuan.product.domain.price.EffectivePriceResolver;
import com.yuanyuan.product.domain.price.PriceLine;
import com.yuanyuan.product.domain.price.ReferencePrice;
import com.yuanyuan.product.domain.price.ReferencePriceCalculator;
import com.yuanyuan.product.domain.price.ReferencePriceCalculator.DailyRecord;
import com.yuanyuan.product.infrastructure.price.OfferDailySalesMapper;
import com.yuanyuan.product.infrastructure.price.OfferPriceMapper;
import com.yuanyuan.product.infrastructure.price.OfferPriceRow;
import com.yuanyuan.product.infrastructure.price.OfferReferencePriceMapper;
import com.yuanyuan.product.infrastructure.price.OfferReferencePriceRow;
import com.yuanyuan.product.infrastructure.price.PriceDailyMapper;
import com.yuanyuan.product.infrastructure.price.PriceDailyRow;
import com.yuanyuan.product.infrastructure.price.PriceStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 每日价格快照与参考价（价格模型“生效与一致性”：当地午夜后生成）：
 * <ol>
 *   <li>price_daily：对有标准价或限时价的 offer 计算业务日 bizDate（America/Los_Angeles）的时间加权价；
 *       on_shelf 取运行时 offer 是否在售且有货（库存模块 inStock；服务类 offer 不在库存结果中，只看在售）
 *   <li>offer_reference_price：由近 90 天 price_daily 计算前期价，并记录计算时有效的已核验 MSRP
 * </ol>
 * 按 offer_id 游标翻页，每个 offer 独立事务；同一业务日重跑覆盖（可重入）。units_sold 待交易模块（迭代 2）合并当日销量，暂为 0。
 */
@Service
public class PriceSnapshotService {

    private static final Logger log = LoggerFactory.getLogger(PriceSnapshotService.class);
    static final int BATCH = 200;

    private final OfferPriceMapper prices;
    private final PriceDailyMapper daily;
    private final OfferReferencePriceMapper references;
    private final PriceStore store;
    private final PricedOffers offers;
    private final StockQueryApi stock;
    private final TransactionTemplate tx;
    private final OfferDailySalesMapper sales;

    PriceSnapshotService(
            OfferPriceMapper prices,
            PriceDailyMapper daily,
            OfferReferencePriceMapper references,
            PriceStore store,
            PricedOffers offers,
            StockQueryApi stock,
            TransactionTemplate tx,
            OfferDailySalesMapper sales) {
        this.sales = sales;
        this.prices = prices;
        this.daily = daily;
        this.references = references;
        this.store = store;
        this.offers = offers;
        this.stock = stock;
        this.tx = tx;
    }

    /** 上一个已结束的业务日（任务在洛杉矶午夜后运行时即“昨天”）。 */
    public static LocalDate lastClosedBizDate(Instant now) {
        return DailyPriceCalculator.bizDateOf(now).minusDays(1);
    }

    /** @return 写入快照的 offer 数 */
    public int run(LocalDate bizDate, Instant now) {
        int written = 0;
        long after = 0;
        while (true) {
            List<Long> ids = prices.pricedOfferIds(after, BATCH);
            if (ids.isEmpty()) {
                break;
            }
            Map<Long, PricedOffer> found = offers.find(ids);
            Map<Long, OfferStockView> stocks = stock.batchGetStock(ids).stream()
                    .collect(Collectors.toMap(OfferStockView::offerId, Function.identity(), (a, b) -> a));
            for (Long offerId : ids) {
                JobRound.item();
                try {
                    Boolean ok =
                            tx.execute(s -> snapshot(offerId, bizDate, found.get(offerId), stocks.get(offerId), now));
                    if (Boolean.TRUE.equals(ok)) {
                        written++;
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn("price snapshot failed for offer {}: {}", offerId, e.toString());
                }
            }
            after = ids.getLast();
            if (ids.size() < BATCH) {
                break;
            }
        }
        return written;
    }

    boolean snapshot(long offerId, LocalDate bizDate, PricedOffer offer, OfferStockView stockView, Instant now) {
        List<OfferPriceRow> rows = store.rows(offerId, DailyPriceCalculator.dayStart(bizDate));
        if (rows.isEmpty()) {
            return false;
        }
        long productId = rows.getFirst().productId;
        List<PriceLine> lines = PriceStore.toLines(rows);
        Optional<DailyPrice> price = DailyPriceCalculator.compute(lines, bizDate);
        boolean onShelf = offer != null
                && PricedOffers.ON_SHELF.equals(offer.status())
                && (stockView == null || stockView.inStock());
        price.ifPresent(p -> {
            PriceDailyRow d = new PriceDailyRow();
            d.offerId = offerId;
            d.bizDate = bizDate;
            d.productId = productId;
            d.effectivePrice = p.effectivePrice().amount();
            d.regularPrice = p.regularPrice().amount();
            d.currency = p.regularPrice().currency().getCurrencyCode();
            d.onSale = p.onSale();
            d.onShelf = onShelf;
            // 当日净销量（OrderPaid − 退款，DailySalesListener 累计，iteration-4 #338）
            BigDecimal sold = sales.unitsSold(offerId, bizDate);
            d.unitsSold = sold == null ? BigDecimal.ZERO : sold;
            d.createdAt = PriceStore.utc(now);
            daily.upsert(d);
        });
        List<DailyRecord> history = daily
                .selectList(new QueryWrapper<PriceDailyRow>()
                        .eq("offer_id", offerId)
                        .between("biz_date", bizDate.minusDays(ReferencePriceCalculator.WINDOW_DAYS - 1L), bizDate))
                .stream()
                .map(d -> new DailyRecord(
                        d.bizDate,
                        PriceStore.money(d.effectivePrice, d.currency),
                        PriceStore.money(d.regularPrice, d.currency),
                        Boolean.TRUE.equals(d.onSale),
                        Boolean.TRUE.equals(d.onShelf)))
                .toList();
        ReferencePrice ref = ReferencePriceCalculator.compute(history, bizDate);
        Money msrp = EffectivePriceResolver.verifiedMsrp(PriceStore.toLines(store.rows(offerId, now)), now)
                .map(PriceLine::amount)
                .orElse(null);
        OfferReferencePriceRow r = new OfferReferencePriceRow();
        r.offerId = offerId;
        r.productId = productId;
        r.wasPrice = ref.wasPrice() == null ? null : ref.wasPrice().amount();
        r.wasDays = ref.wasDays();
        r.saleDays90 = ref.saleDays90();
        r.wasEligible = ref.wasEligible();
        r.msrp = msrp == null ? null : msrp.amount();
        r.currency = rows.getFirst().currency;
        r.computedAt = PriceStore.utc(now);
        references.upsert(r);
        return price.isPresent();
    }
}
