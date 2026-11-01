package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.domain.price.MsrpVerifyStatus;
import com.yuanyuan.product.domain.price.PriceLine;
import com.yuanyuan.product.domain.price.PriceStatus;
import com.yuanyuan.product.domain.price.ReferencePrice;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 价格表的读写与行 ↔ 领域对象转换。时间列一律 UTC（DATETIME(3)）。 */
@Component
public class PriceStore {

    private final OfferPriceMapper prices;
    private final PriceChangeLogMapper logs;
    private final OfferReferencePriceMapper references;

    PriceStore(OfferPriceMapper prices, PriceChangeLogMapper logs, OfferReferencePriceMapper references) {
        this.prices = prices;
        this.logs = logs;
        this.references = references;
    }

    // ---------- 转换 ----------

    public static Money money(BigDecimal amount, String currency) {
        return amount == null ? null : Money.of(amount, Currency.getInstance(currency));
    }

    public static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    public static LocalDateTime utc(Instant t) {
        return t == null ? null : LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }

    public static PriceLine toLine(OfferPriceRow r) {
        return new PriceLine(
                r.id,
                PriceType.valueOf(r.priceType),
                money(r.amount, r.currency),
                instant(r.startAt),
                instant(r.endAt),
                PriceStatus.valueOf(r.status),
                r.msrpVerifyStatus == null ? null : MsrpVerifyStatus.valueOf(r.msrpVerifyStatus));
    }

    public static List<PriceLine> toLines(List<OfferPriceRow> rows) {
        return rows.stream().map(PriceStore::toLine).toList();
    }

    // ---------- 读 ----------

    /** 未取消、且在 notEndedBefore 时刻仍未结束的价格行（默认价格表）。 */
    public Map<Long, List<OfferPriceRow>> rows(Collection<Long> offerIds, Instant notEndedBefore) {
        Map<Long, List<OfferPriceRow>> out = new LinkedHashMap<>();
        if (offerIds.isEmpty()) {
            return out;
        }
        LocalDateTime t = utc(notEndedBefore);
        List<OfferPriceRow> found = prices.selectList(new QueryWrapper<OfferPriceRow>()
                .in("offer_id", offerIds)
                .eq("price_list_id", 0)
                .ne("status", PriceStatus.CANCELED.name())
                .and(w -> w.isNull("end_at").or().gt("end_at", t)));
        for (OfferPriceRow r : found) {
            out.computeIfAbsent(r.offerId, k -> new java.util.ArrayList<>()).add(r);
        }
        return out;
    }

    public List<OfferPriceRow> rows(long offerId, Instant notEndedBefore) {
        return rows(List.of(offerId), notEndedBefore).getOrDefault(offerId, List.of());
    }

    public Map<Long, List<PriceLine>> lines(Collection<Long> offerIds, Instant notEndedBefore) {
        return rows(offerIds, notEndedBefore).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> toLines(e.getValue())));
    }

    public Map<Long, OfferReferencePriceRow> referenceRows(Collection<Long> offerIds) {
        if (offerIds.isEmpty()) {
            return Map.of();
        }
        return references.selectByIds(offerIds).stream().collect(Collectors.toMap(r -> r.offerId, r -> r));
    }

    public Map<Long, ReferencePrice> references(Collection<Long> offerIds) {
        Map<Long, ReferencePrice> out = new HashMap<>();
        referenceRows(offerIds)
                .forEach((id, r) -> out.put(
                        id,
                        new ReferencePrice(
                                money(r.wasPrice, r.currency),
                                r.wasDays,
                                r.saleDays90,
                                Boolean.TRUE.equals(r.wasEligible))));
        return out;
    }

    /** 各 offer 的当前价格版本；从未生效过价格的 offer 为 0。 */
    public Map<Long, Long> versions(Collection<Long> offerIds) {
        Map<Long, Long> out = new HashMap<>();
        if (offerIds.isEmpty()) {
            return out;
        }
        for (Map<String, Object> m : logs.maxVersions(offerIds)) {
            out.put(((Number) m.get("offer_id")).longValue(), ((Number) m.get("v")).longValue());
        }
        return out;
    }

    // ---------- 写 ----------

    /** 条件更新（id + version）；影响 0 行即并发冲突。 */
    public void update(OfferPriceRow row, Instant now, java.util.function.Consumer<UpdateWrapper<OfferPriceRow>> set) {
        UpdateWrapper<OfferPriceRow> w = new UpdateWrapper<OfferPriceRow>()
                .eq("id", row.id)
                .eq("version", row.version)
                .set("version", row.version + 1)
                .set("updated_at", utc(now));
        set.accept(w);
        if (prices.update(null, w) == 0) {
            throw new BizException(PriceError.PRICE_CONCURRENT_UPDATE);
        }
        row.version = row.version + 1;
    }

    /** 下一个价格版本（offer 内单调递增；唯一键 (offer_id, price_version) 兜底并发）。 */
    public long nextVersion(long offerId) {
        return versions(List.of(offerId)).getOrDefault(offerId, 0L) + 1;
    }
}
