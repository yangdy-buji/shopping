package com.yuanyuan.product.application.price;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.application.price.PricedOfferLookup.PricedOffer;
import com.yuanyuan.product.domain.price.EffectivePrice;
import com.yuanyuan.product.domain.price.EffectivePriceResolver;
import com.yuanyuan.product.domain.price.PriceCodes;
import com.yuanyuan.product.domain.price.PriceLine;
import com.yuanyuan.product.domain.price.PricePlanner;
import com.yuanyuan.product.domain.price.PricePlanner.Plan;
import com.yuanyuan.product.domain.price.PriceStatus;
import com.yuanyuan.product.infrastructure.price.OfferPriceMapper;
import com.yuanyuan.product.infrastructure.price.OfferPriceRow;
import com.yuanyuan.product.infrastructure.price.PriceChangeLogMapper;
import com.yuanyuan.product.infrastructure.price.PriceChangeLogRow;
import com.yuanyuan.product.infrastructure.price.PriceStore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * 价格写入的唯一出口：按 {@link PricePlanner} 的计划写 offer_price；立即生效的改价追加 price_change_log（价格版本 +1）
 * 并在同一事务内发布 PriceChanged。未来生效的行由定时任务到点记日志、发事件。调用方负责事务。
 */
@Component
class PriceWriter {

    private final OfferPriceMapper prices;
    private final PriceChangeLogMapper logs;
    private final PriceStore store;
    private final ApplicationEventPublisher events;

    PriceWriter(
            OfferPriceMapper prices, PriceChangeLogMapper logs, PriceStore store, ApplicationEventPublisher events) {
        this.prices = prices;
        this.logs = logs;
        this.store = store;
        this.events = events;
    }

    /** 一次已获准的改价（未触发护栏、已确认或已审批）。 */
    record Change(
            PricedOffer offer,
            PriceType type,
            Money amount,
            Instant startAt,
            Instant endAt,
            ChangeSource source,
            Long requestRef,
            long operatorId,
            Long approvedBy,
            String reason) {}

    /** 写入并返回新 offer_price.id。 */
    long apply(Change c, Instant now) {
        List<OfferPriceRow> rows = store.rows(c.offer().offerId(), now);
        List<PriceLine> before = PriceStore.toLines(rows);
        Plan plan = PricePlanner.plan(c.type(), c.amount(), c.startAt(), c.endAt(), before, now);
        Map<Long, OfferPriceRow> byId = rows.stream().collect(Collectors.toMap(r -> r.id, Function.identity()));
        for (PricePlanner.Truncate t : plan.truncations()) {
            OfferPriceRow r = byId.get(t.lineId());
            boolean ended = !t.newEnd().isAfter(now);
            store.update(r, now, w -> {
                w.set("end_at", PriceStore.utc(t.newEnd()));
                if (ended) {
                    w.set("status", PriceStatus.EXPIRED.name());
                }
            });
        }
        for (Long id : plan.cancellations()) {
            store.update(byId.get(id), now, w -> w.set("status", PriceStatus.CANCELED.name()));
        }
        OfferPriceRow row = new OfferPriceRow();
        row.offerId = c.offer().offerId();
        row.productId = c.offer().productId();
        row.sellerId = c.offer().sellerId();
        row.priceType = c.type().name();
        row.amount = c.amount().amount();
        row.currency = c.amount().currency().getCurrencyCode();
        row.startAt = PriceStore.utc(plan.startAt());
        row.endAt = PriceStore.utc(plan.endAt());
        row.priceListId = 0L;
        row.status = plan.status().name();
        row.version = 0;
        row.createdBy = c.operatorId();
        row.approvedBy = c.approvedBy();
        row.createdAt = PriceStore.utc(now);
        row.updatedAt = row.createdAt;
        prices.insert(row);
        if (plan.effectiveNow()) {
            Money old = oldAmount(c.type(), before, plan.startAt());
            recordEffective(
                    c.offer().offerId(),
                    c.offer().productId(),
                    c.offer().sellerId(),
                    c.type(),
                    old,
                    c.amount(),
                    plan.startAt(),
                    c.source(),
                    c.requestRef(),
                    c.operatorId(),
                    c.reason(),
                    now);
        }
        return row.id;
    }

    /** 改价前该类型的当前金额：REGULAR / COST 取同类型旧值；SALE 取开始时刻的有效单价（一般是标准价）。 */
    static Money oldAmount(PriceType type, List<PriceLine> before, Instant at) {
        if (type == PriceType.SALE) {
            return EffectivePriceResolver.resolve(0, 0, before, null, 0, at)
                    .map(EffectivePrice::unitPrice)
                    .orElse(null);
        }
        return EffectivePriceResolver.pick(before, type, at)
                .map(PriceLine::amount)
                .orElse(null);
    }

    /**
     * 价格已生效：追加变更日志（价格版本 +1），REGULAR / SALE / MSRP 发布 PriceChanged（COST 不对外）。
     *
     * @return 新的价格版本
     */
    long recordEffective(
            long offerId,
            long productId,
            long sellerId,
            PriceType type,
            Money oldAmount,
            Money newAmount,
            Instant effectiveAt,
            ChangeSource source,
            Long requestRef,
            long operatorId,
            String reason,
            Instant now) {
        long version = store.nextVersion(offerId);
        PriceChangeLogRow log = new PriceChangeLogRow();
        log.offerId = offerId;
        log.productId = productId;
        log.priceType = type.name();
        log.oldAmount = Optional.ofNullable(oldAmount).map(Money::amount).orElse(null);
        log.newAmount = newAmount.amount();
        log.currency = newAmount.currency().getCurrencyCode();
        log.effectiveAt = PriceStore.utc(effectiveAt);
        log.source = source.name();
        log.requestRef = requestRef;
        log.operatorId = operatorId;
        log.reason = reason;
        log.priceVersion = version;
        log.createdAt = PriceStore.utc(now);
        try {
            logs.insert(log);
        } catch (DuplicateKeyException e) {
            throw new BizException(
                    PriceError.PRICE_CONCURRENT_UPDATE, PriceError.PRICE_CONCURRENT_UPDATE.defaultMessage(), e);
        }
        if (type != PriceType.COST) {
            events.publishEvent(new PriceChanged(
                    DomainEvent.newEventId(),
                    String.valueOf(offerId),
                    now,
                    offerId,
                    productId,
                    sellerId,
                    PriceCodes.eventType(type),
                    oldAmount,
                    newAmount,
                    version,
                    effectiveAt,
                    BizCoded.NONE));
        }
        return version;
    }
}
