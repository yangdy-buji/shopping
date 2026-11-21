package com.yuanyuan.product.application.price;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.product.PriceApprovalRequested;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.GuardrailHit;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.application.price.PricedOfferLookup.PricedOffer;
import com.yuanyuan.product.domain.price.EffectivePriceResolver;
import com.yuanyuan.product.domain.price.Guardrail;
import com.yuanyuan.product.domain.price.MsrpVerifyStatus;
import com.yuanyuan.product.domain.price.PriceHints;
import com.yuanyuan.product.domain.price.PriceLine;
import com.yuanyuan.product.domain.price.PricePlanner;
import com.yuanyuan.product.domain.price.PriceStatus;
import com.yuanyuan.product.infrastructure.price.OfferPriceMapper;
import com.yuanyuan.product.infrastructure.price.OfferPriceRow;
import com.yuanyuan.product.infrastructure.price.PriceChangeLogMapper;
import com.yuanyuan.product.infrastructure.price.PriceChangeLogRow;
import com.yuanyuan.product.infrastructure.price.PriceChangeRequestMapper;
import com.yuanyuan.product.infrastructure.price.PriceChangeRequestRow;
import com.yuanyuan.product.infrastructure.price.PriceStore;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 改价（所有入口共用）：校验 offer → 结构校验（窗口、重叠）→ 护栏 → 落改价单 → 未触发护栏即写入。
 * 护栏只作用于 REGULAR / SALE；比较基准是当前标准售价，成本取库存移动加权成本（没有入库记录时取当前 COST 行，iteration-4 #338）。
 */
@Service
class PriceChangeService implements PriceSellerApi {

    static final int MAX_ITEMS = 200;

    private final PricedOffers offers;
    private final PriceStore store;
    private final PriceWriter writer;
    private final PriceGuardrails guardrails;
    private final PriceChangeRequestMapper requests;
    private final PriceChangeLogMapper logs;
    private final OfferPriceMapper prices;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final StockQueryApi stock;

    PriceChangeService(
            PricedOffers offers,
            PriceStore store,
            PriceWriter writer,
            PriceGuardrails guardrails,
            PriceChangeRequestMapper requests,
            PriceChangeLogMapper logs,
            OfferPriceMapper prices,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            Clock clock,
            StockQueryApi stock) {
        this.stock = stock;
        this.offers = offers;
        this.store = store;
        this.writer = writer;
        this.guardrails = guardrails;
        this.requests = requests;
        this.logs = logs;
        this.prices = prices;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
    }

    /** 单条的护栏评估结果（预览与改价共用）。 */
    record Evaluation(
            PricedOffer offer, PriceItem item, Money current, List<GuardrailHit> hits, ChangeRequestStatus status) {}

    @Override
    @Transactional
    public PriceChangeResult changePrices(long sellerId, ChangePriceCommand cmd) {
        validate(cmd);
        List<PriceChangeRequestRow> existing = byRequest(sellerId, cmd.requestId());
        if (!existing.isEmpty()) {
            return result(cmd.requestId(), existing);
        }
        Instant now = clock.instant();
        List<Evaluation> evaluations = evaluate(sellerId, cmd.items(), now);
        List<PriceChangeRequestRow> rows = new ArrayList<>();
        for (Evaluation e : evaluations) {
            PriceChangeRequestRow r = newRequest(sellerId, cmd, e, now);
            try {
                requests.insert(r);
            } catch (DuplicateKeyException ex) {
                // 同一请求内重复的 (offer, 类型)，或并发重放同一 requestId
                throw new BizException(
                        PriceError.PRICE_CONCURRENT_UPDATE, PriceError.PRICE_CONCURRENT_UPDATE.defaultMessage(), ex);
            }
            if (e.status() == ChangeRequestStatus.APPLIED) {
                r.priceId = writer.apply(change(e.offer(), r, cmd.operatorId(), null), now);
                requests.updateById(r);
            } else if (e.status() == ChangeRequestStatus.PENDING_APPROVAL) {
                events.publishEvent(new PriceApprovalRequested(
                        DomainEvent.newEventId(),
                        String.valueOf(r.id),
                        now,
                        r.id,
                        sellerId,
                        e.offer().offerId(),
                        e.hits().stream().map(Enum::name).toList(),
                        BizCoded.NONE));
            }
            rows.add(r);
        }
        return result(cmd.requestId(), rows);
    }

    @Override
    @Transactional
    public PriceChangeResult confirmChanges(long sellerId, String requestId, long operatorId) {
        List<PriceChangeRequestRow> rows = byRequest(sellerId, requestId);
        if (rows.isEmpty()) {
            throw new BizException(PriceError.PRICE_REQUEST_NOT_FOUND);
        }
        Instant now = clock.instant();
        for (PriceChangeRequestRow r : rows) {
            if (!ChangeRequestStatus.NEED_CONFIRM.name().equals(r.status)) {
                continue;
            }
            PricedOffer offer = offers.priceable(sellerId, r.offerId);
            PriceRequests.transition(
                    requests, r, ChangeRequestStatus.NEED_CONFIRM, ChangeRequestStatus.APPLIED, now, null, null);
            r.priceId = writer.apply(change(offer, r, operatorId, null), now);
            requests.updateById(r);
        }
        return result(requestId, rows);
    }

    @Override
    @Transactional(readOnly = true)
    public BatchPricePreview previewBatch(long sellerId, ChangePriceCommand cmd) {
        validateItems(cmd.items());
        List<Evaluation> evaluations = evaluate(sellerId, cmd.items(), clock.instant());
        BigDecimal sum = BigDecimal.ZERO;
        int counted = 0;
        List<PriceItemResult> flagged = new ArrayList<>();
        for (Evaluation e : evaluations) {
            if (e.current() != null
                    && e.current().isPositive()
                    && isGuarded(e.item().type())) {
                sum = sum.add(e.item()
                        .amount()
                        .amount()
                        .subtract(e.current().amount())
                        .multiply(BigDecimal.valueOf(100))
                        .divide(e.current().amount(), 4, RoundingMode.HALF_UP));
                counted++;
            }
            previewItem(e.item(), e.hits(), e.status()).ifPresent(flagged::add);
        }
        BigDecimal avg = counted == 0
                ? BigDecimal.ZERO.setScale(2)
                : sum.divide(BigDecimal.valueOf(counted), 2, RoundingMode.HALF_UP);
        int affected =
                (int) cmd.items().stream().map(PriceItem::offerId).distinct().count();
        return new BatchPricePreview(affected, avg, flagged);
    }

    /**
     * 预览里要列出的条目：触发护栏的，或带设价提示的（低于 $0.50，变更 iteration-5 #782）。只有提示、没有护栏命中的条目状态照常为 APPLIED
     * （会直接生效），hits 为空——提示不让它变成 NEED_CONFIRM / PENDING_APPROVAL。
     */
    static java.util.Optional<PriceItemResult> previewItem(
            PriceItem item, List<GuardrailHit> hits, ChangeRequestStatus status) {
        List<com.yuanyuan.product.api.PriceHint> hints = PriceHints.of(item.type(), item.amount());
        if (hits.isEmpty() && hints.isEmpty()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new PriceItemResult(
                item.offerId(), item.type(), status, hits, PriceRequests.message(status), 0, hints));
    }

    @Override
    public long scheduleSale(long sellerId, ScheduleSaleCommand cmd) {
        ChangePriceCommand change = new ChangePriceCommand(
                cmd.requestId(),
                ChangeSource.FORM,
                null,
                List.of(new PriceItem(cmd.offerId(), PriceType.SALE, cmd.amount(), cmd.startAt(), cmd.endAt())),
                cmd.operatorId());
        // 改价单在独立事务中提交：触发护栏时单据保留，之后可确认或审批
        PriceChangeResult result = tx.execute(s -> changePrices(sellerId, change));
        PriceItemResult item = result.items().getFirst();
        Map<String, Object> details = Map.of(
                "requestId", cmd.requestId(),
                "changeRequestId", String.valueOf(item.changeRequestId()),
                "status", item.status().name(),
                "hits", item.hits().stream().map(Enum::name).toList());
        return switch (item.status()) {
            case APPLIED -> requests.selectById(item.changeRequestId()).priceId;
            case REJECTED ->
                throw new BizException(
                        PriceError.PRICE_GUARDRAIL_BLOCKED,
                        PriceError.PRICE_GUARDRAIL_BLOCKED.defaultMessage(),
                        details);
            default ->
                throw new BizException(
                        PriceError.PRICE_GUARDRAIL_CONFIRM_REQUIRED,
                        PriceError.PRICE_GUARDRAIL_CONFIRM_REQUIRED.defaultMessage(),
                        details);
        };
    }

    @Override
    @Transactional
    public void cancelSale(long sellerId, long priceId, long operatorId) {
        OfferPriceRow row = prices.selectById(priceId);
        if (row == null || !PriceType.SALE.name().equals(row.priceType) || row.sellerId != sellerId) {
            throw new BizException(PriceError.PRICE_NOT_FOUND);
        }
        Instant now = clock.instant();
        PriceLine line = PriceStore.toLine(row);
        boolean open = (line.status() == PriceStatus.SCHEDULED || line.status() == PriceStatus.ACTIVE)
                && (line.endAt() == null || line.endAt().isAfter(now));
        if (!open) {
            throw new BizException(PriceError.PRICE_STATE);
        }
        boolean wasEffective = line.window().contains(now);
        store.update(row, now, w -> w.set("status", PriceStatus.CANCELED.name()));
        if (wasEffective) {
            List<PriceLine> after = PriceStore.toLines(store.rows(row.offerId, now));
            Money unitAfter = EffectivePriceResolver.resolve(0, 0, after, null, 0, now)
                    .map(p -> p.unitPrice())
                    .orElse(line.amount());
            writer.recordEffective(
                    row.offerId,
                    row.productId,
                    row.sellerId,
                    PriceType.SALE,
                    line.amount(),
                    unitAfter,
                    now,
                    ChangeSource.FORM,
                    null,
                    operatorId,
                    "sale canceled",
                    now);
        }
    }

    @Override
    @Transactional
    public long submitMsrp(long sellerId, long offerId, Money msrp, String evidenceRef, long operatorId) {
        PricedOffer offer = offers.priceable(sellerId, offerId);
        PricePlanner.requirePositive(msrp);
        if (evidenceRef == null || evidenceRef.isBlank() || evidenceRef.length() > 512) {
            throw new BizException(PriceError.PRICE_EVIDENCE_REQUIRED);
        }
        Instant now = clock.instant();
        // 新提交替代仍在待核验的旧提交；已核验的 MSRP 在新提交核验通过前继续有效
        for (OfferPriceRow r : store.rows(offerId, now)) {
            if (PriceType.MSRP.name().equals(r.priceType)
                    && MsrpVerifyStatus.PENDING.name().equals(r.msrpVerifyStatus)) {
                store.update(r, now, w -> w.set("status", PriceStatus.CANCELED.name()));
            }
        }
        OfferPriceRow row = new OfferPriceRow();
        row.offerId = offerId;
        row.productId = offer.productId();
        row.sellerId = sellerId;
        row.priceType = PriceType.MSRP.name();
        row.amount = msrp.amount();
        row.currency = msrp.currency().getCurrencyCode();
        row.priceListId = 0L;
        row.evidenceRef = evidenceRef.trim();
        row.msrpVerifyStatus = MsrpVerifyStatus.PENDING.name();
        row.status = PriceStatus.ACTIVE.name();
        row.version = 0;
        row.createdBy = operatorId;
        row.createdAt = PriceStore.utc(now);
        row.updatedAt = row.createdAt;
        prices.insert(row);
        return row.id;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<PriceChangeLogView> listChangeLog(long sellerId, long offerId, PageQuery page) {
        offers.owned(sellerId, offerId);
        long total = logs.selectCount(new QueryWrapper<PriceChangeLogRow>().eq("offer_id", offerId));
        List<PriceChangeLogRow> rows = logs.selectList(new QueryWrapper<PriceChangeLogRow>()
                .eq("offer_id", offerId)
                .orderByDesc("price_version")
                .orderByDesc("id")
                .last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(rows.stream().map(PriceChangeService::logView).toList(), total, page);
    }

    @Override
    @Transactional(readOnly = true)
    public OfferPricesView getOfferPrices(long sellerId, long offerId) {
        PricedOffer offer = offers.owned(sellerId, offerId);
        List<OfferPriceRow> rows = prices.selectList(new QueryWrapper<OfferPriceRow>()
                .eq("offer_id", offerId)
                .ne("status", PriceStatus.CANCELED.name())
                .orderByDesc("created_at")
                .orderByDesc("id")
                .last("LIMIT 100"));
        return new OfferPricesView(
                offerId,
                offer.productId() == null ? 0 : offer.productId(),
                store.versions(List.of(offerId)).getOrDefault(offerId, 0L),
                rows.stream().map(PriceViews::line).toList(),
                PriceViews.reference(store.referenceRows(List.of(offerId)).get(offerId)));
    }

    // ---------- 内部 ----------

    private List<Evaluation> evaluate(long sellerId, List<PriceItem> items, Instant now) {
        Map<Long, PricedOffer> found =
                offers.find(items.stream().map(PriceItem::offerId).distinct().toList());
        Map<Long, List<PriceLine>> lines = store.lines(found.keySet(), now);
        // 成本优先取库存移动加权成本（入库调整单维护），没有入库记录时退回 COST 价格行（iteration-4 #338）
        Map<Long, Money> avgCosts = found.isEmpty() ? Map.of() : stock.averageCosts(List.copyOf(found.keySet()));
        List<Guardrail> rails = guardrails.all();
        List<Evaluation> out = new ArrayList<>();
        for (PriceItem item : items) {
            PricedOffer offer = PricedOffers.priceable(sellerId, item.offerId(), found);
            if (item.type() == null || item.type() == PriceType.MSRP) {
                throw new BizException(PriceError.PRICE_TYPE_NOT_ALLOWED);
            }
            List<PriceLine> current = lines.getOrDefault(item.offerId(), List.of());
            // 结构校验先于护栏：窗口非法、限时价重叠直接报错
            PricePlanner.plan(item.type(), item.amount(), item.startAt(), item.endAt(), current, now);
            Money currentAmount = PriceWriter.oldAmount(item.type(), current, now);
            List<GuardrailHit> hits = List.of();
            ChangeRequestStatus status = ChangeRequestStatus.APPLIED;
            if (isGuarded(item.type())) {
                Money regular = EffectivePriceResolver.pick(current, PriceType.REGULAR, now)
                        .map(PriceLine::amount)
                        .orElse(null);
                Money cost = avgCosts.containsKey(item.offerId())
                        ? avgCosts.get(item.offerId())
                        : EffectivePriceResolver.pick(current, PriceType.COST, now)
                                .map(PriceLine::amount)
                                .orElse(null);
                Guardrail g = Guardrail.nearest(rails, item.offerId(), offer.categoryId());
                hits = g.evaluate(regular, item.amount(), cost);
                if (Guardrail.blocks(hits)) {
                    status = ChangeRequestStatus.REJECTED;
                } else if (!hits.isEmpty()) {
                    status = g.requireApproval()
                            ? ChangeRequestStatus.PENDING_APPROVAL
                            : ChangeRequestStatus.NEED_CONFIRM;
                }
            }
            out.add(new Evaluation(offer, item, currentAmount, hits, status));
        }
        return out;
    }

    private static boolean isGuarded(PriceType type) {
        return type == PriceType.REGULAR || type == PriceType.SALE;
    }

    private static PriceWriter.Change change(
            PricedOffer offer, PriceChangeRequestRow r, long operatorId, Long approvedBy) {
        return new PriceWriter.Change(
                offer,
                PriceType.valueOf(r.priceType),
                PriceStore.money(r.newAmount, r.currency),
                PriceStore.instant(r.startAt),
                PriceStore.instant(r.endAt),
                ChangeSource.valueOf(r.source),
                r.id,
                operatorId,
                approvedBy,
                r.reason);
    }

    static PriceWriter.Change approvedChange(PricedOffer offer, PriceChangeRequestRow r, long approverId) {
        // 审批通过：日志的操作人仍记发起人，审批人记在 approved_by
        return change(offer, r, r.operatorId, approverId);
    }

    private PriceChangeRequestRow newRequest(long sellerId, ChangePriceCommand cmd, Evaluation e, Instant now) {
        PriceChangeRequestRow r = new PriceChangeRequestRow();
        r.requestId = cmd.requestId();
        r.sellerId = sellerId;
        r.offerId = e.item().offerId();
        r.productId = e.offer().productId();
        r.priceType = e.item().type().name();
        r.currentAmount = Optional.ofNullable(e.current()).map(Money::amount).orElse(null);
        r.newAmount = e.item().amount().amount();
        r.currency = e.item().amount().currency().getCurrencyCode();
        r.startAt = PriceStore.utc(e.item().startAt());
        r.endAt = PriceStore.utc(e.item().endAt());
        r.source = (cmd.source() == null ? ChangeSource.FORM : cmd.source()).name();
        r.guardrailHits = e.hits().isEmpty() ? null : PriceRequests.hitsJson(e.hits());
        r.status = e.status().name();
        r.operatorId = cmd.operatorId();
        r.reason = cmd.reason() == null || cmd.reason().isBlank()
                ? null
                : cmd.reason().trim();
        r.version = 0;
        r.createdAt = PriceStore.utc(now);
        r.updatedAt = r.createdAt;
        return r;
    }

    private List<PriceChangeRequestRow> byRequest(long sellerId, String requestId) {
        return requests.selectList(new QueryWrapper<PriceChangeRequestRow>()
                .eq("request_id", requestId)
                .eq("seller_id", sellerId)
                .orderByAsc("created_at")
                .orderByAsc("id"));
    }

    private static PriceChangeResult result(String requestId, List<PriceChangeRequestRow> rows) {
        return new PriceChangeResult(
                requestId,
                rows.stream()
                        .map(r -> {
                            ChangeRequestStatus s = ChangeRequestStatus.valueOf(r.status);
                            return new PriceItemResult(
                                    r.offerId,
                                    PriceType.valueOf(r.priceType),
                                    s,
                                    PriceRequests.hits(r.guardrailHits),
                                    PriceRequests.message(s),
                                    r.id,
                                    // 设价提示按金额重算（重放与确认同样带上，变更 iteration-5 #782）
                                    PriceHints.of(PriceType.valueOf(r.priceType), amount(r)));
                        })
                        .toList());
    }

    private static Money amount(PriceChangeRequestRow r) {
        return r.newAmount == null || r.currency == null
                ? null
                : Money.of(r.newAmount, java.util.Currency.getInstance(r.currency));
    }

    private static void validate(ChangePriceCommand cmd) {
        if (cmd.requestId() == null
                || cmd.requestId().isBlank()
                || cmd.requestId().length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.requestIdRequired"));
        }
        validateItems(cmd.items());
    }

    private static void validateItems(List<PriceItem> items) {
        if (items == null || items.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.itemsRequired"));
        }
        if (items.size() > MAX_ITEMS) {
            throw new BizException(PriceError.PRICE_TOO_MANY_ITEMS);
        }
        if (new LinkedHashSet<>(items.stream()
                                .map(i -> i.offerId() + ":" + i.type())
                                .toList())
                        .size()
                != items.size()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.duplicatePriceItem"));
        }
    }

    private static PriceChangeLogView logView(PriceChangeLogRow r) {
        return new PriceChangeLogView(
                r.id,
                r.offerId,
                PriceType.valueOf(r.priceType),
                PriceStore.money(r.oldAmount, r.currency),
                PriceStore.money(r.newAmount, r.currency),
                PriceStore.instant(r.effectiveAt),
                ChangeSource.valueOf(r.source),
                r.requestRef,
                r.operatorId,
                r.reason,
                r.priceVersion,
                PriceStore.instant(r.createdAt));
    }
}
