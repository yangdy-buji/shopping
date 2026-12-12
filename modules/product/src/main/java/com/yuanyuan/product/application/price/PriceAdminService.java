package com.yuanyuan.product.application.price;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.GuardrailScope;
import com.yuanyuan.product.api.PriceAdminApi;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.application.price.PricedOfferLookup.PricedOffer;
import com.yuanyuan.product.domain.price.DailyPriceCalculator;
import com.yuanyuan.product.domain.price.EffectivePrice;
import com.yuanyuan.product.domain.price.EffectivePriceResolver;
import com.yuanyuan.product.domain.price.MsrpVerifyStatus;
import com.yuanyuan.product.domain.price.PriceLine;
import com.yuanyuan.product.domain.price.PriceStatus;
import com.yuanyuan.product.domain.price.StrikeType;
import com.yuanyuan.product.infrastructure.price.OfferPriceMapper;
import com.yuanyuan.product.infrastructure.price.OfferPriceRow;
import com.yuanyuan.product.infrastructure.price.PriceChangeRequestMapper;
import com.yuanyuan.product.infrastructure.price.PriceChangeRequestRow;
import com.yuanyuan.product.infrastructure.price.PriceDailyMapper;
import com.yuanyuan.product.infrastructure.price.PriceDailyRow;
import com.yuanyuan.product.infrastructure.price.PriceGuardrailMapper;
import com.yuanyuan.product.infrastructure.price.PriceGuardrailRow;
import com.yuanyuan.product.infrastructure.price.PriceStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 价格治理：改价审批、护栏、MSRP 核验、划线价证据。 */
@Service
class PriceAdminService implements PriceAdminApi {

    /** MSRP 核验有效期（价格模型“价格类型”：核验有效期 90 天）。 */
    static final Duration MSRP_VALIDITY = Duration.ofDays(90);

    static final BigDecimal MAX_PCT = new BigDecimal("999.99");

    private final PricedOffers offers;
    private final PriceStore store;
    private final PriceWriter writer;
    private final PriceChangeRequestMapper requests;
    private final PriceGuardrailMapper guardrailMapper;
    private final PriceGuardrails guardrails;
    private final OfferPriceMapper prices;
    private final PriceDailyMapper daily;
    private final Clock clock;

    PriceAdminService(
            PricedOffers offers,
            PriceStore store,
            PriceWriter writer,
            PriceChangeRequestMapper requests,
            PriceGuardrailMapper guardrailMapper,
            PriceGuardrails guardrails,
            OfferPriceMapper prices,
            PriceDailyMapper daily,
            Clock clock) {
        this.offers = offers;
        this.store = store;
        this.writer = writer;
        this.requests = requests;
        this.guardrailMapper = guardrailMapper;
        this.guardrails = guardrails;
        this.prices = prices;
        this.daily = daily;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void approveChange(long changeRequestId, long approverId, boolean approve, String reason) {
        PriceChangeRequestRow r = requests.selectById(changeRequestId);
        if (r == null) {
            throw new BizException(PriceError.PRICE_REQUEST_NOT_FOUND);
        }
        if (!ChangeRequestStatus.PENDING_APPROVAL.name().equals(r.status)) {
            throw new BizException(PriceError.PRICE_REQUEST_STATE);
        }
        if (r.operatorId == approverId) {
            throw new BizException(PriceError.PRICE_SELF_APPROVAL);
        }
        String note = reason == null || reason.isBlank() ? null : reason.trim();
        Instant now = clock.instant();
        if (!approve) {
            if (note == null) {
                throw new BizException(PriceError.PRICE_REASON_REQUIRED);
            }
            PriceRequests.transition(
                    requests,
                    r,
                    ChangeRequestStatus.PENDING_APPROVAL,
                    ChangeRequestStatus.REJECTED,
                    now,
                    approverId,
                    note);
            return;
        }
        PricedOffer offer = offers.priceable(r.sellerId, r.offerId);
        PriceRequests.transition(
                requests, r, ChangeRequestStatus.PENDING_APPROVAL, ChangeRequestStatus.APPLIED, now, approverId, null);
        r.priceId = writer.apply(PriceChangeService.approvedChange(offer, r, approverId), now);
        requests.updateById(r);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<PriceChangeRequestView> listPendingApprovals(PageQuery page) {
        QueryWrapper<PriceChangeRequestRow> w =
                new QueryWrapper<PriceChangeRequestRow>().eq("status", ChangeRequestStatus.PENDING_APPROVAL.name());
        long total = requests.selectCount(w);
        List<PriceChangeRequestRow> rows = requests.selectList(new QueryWrapper<PriceChangeRequestRow>()
                .eq("status", ChangeRequestStatus.PENDING_APPROVAL.name())
                .orderByAsc("created_at")
                .orderByAsc("id")
                .last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(rows.stream().map(PriceAdminService::requestView).toList(), total, page);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<PendingMsrpView> listPendingMsrp(PageQuery page) {
        long total = prices.selectCount(pendingMsrp());
        List<OfferPriceRow> rows = prices.selectList(pendingMsrp()
                .orderByAsc("created_at")
                .orderByAsc("id")
                .last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(
                rows.stream()
                        .map(r -> new PendingMsrpView(
                                r.id,
                                r.offerId,
                                r.productId,
                                Money.of(r.amount, java.util.Currency.getInstance(r.currency)),
                                r.evidenceRef,
                                r.createdBy,
                                r.createdAt.toInstant(java.time.ZoneOffset.UTC)))
                        .toList(),
                total,
                page);
    }

    private static QueryWrapper<OfferPriceRow> pendingMsrp() {
        return new QueryWrapper<OfferPriceRow>()
                .eq("price_type", "MSRP")
                .eq("msrp_verify_status", MsrpVerifyStatus.PENDING.name())
                .notIn("status", PriceStatus.CANCELED.name(), PriceStatus.EXPIRED.name());
    }

    /**
     * 保存改价护栏（按范围与范围 id 唯一，GLOBAL 的范围 id 为 0）：校验降价、涨价、最低毛利百分比与价格上下限，没有就新建，已有的整行覆盖
     * （显式写 null 以便清空阈值）。
     */
    @Override
    @Transactional
    public void saveGuardrail(SaveGuardrailCommand cmd) {
        if (cmd.scope() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.scopeRequired"));
        }
        long scopeId = cmd.scope() == GuardrailScope.GLOBAL ? 0 : cmd.scopeId();
        if (cmd.scope() != GuardrailScope.GLOBAL && scopeId <= 0) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.scopeIdRequired"));
        }
        pct(cmd.maxDropPct(), new BigDecimal("100"));
        pct(cmd.maxRisePct(), MAX_PCT);
        pct(cmd.minMarginPct(), new BigDecimal("100"));
        if (cmd.minPrice() != null && cmd.minPrice().isNegative()
                || cmd.maxPrice() != null && !cmd.maxPrice().isPositive()
                || cmd.minPrice() != null
                        && cmd.maxPrice() != null
                        && cmd.minPrice().greaterThan(cmd.maxPrice())) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.priceRange"));
        }
        Instant now = clock.instant();
        PriceGuardrailRow row = guardrailMapper.selectOne(new QueryWrapper<PriceGuardrailRow>()
                .eq("scope", cmd.scope().name())
                .eq("scope_id", scopeId));
        boolean insert = row == null;
        if (insert) {
            row = new PriceGuardrailRow();
            row.scope = cmd.scope().name();
            row.scopeId = scopeId;
            row.createdAt = PriceStore.utc(now);
        }
        row.minPrice = amount(cmd.minPrice());
        row.maxPrice = amount(cmd.maxPrice());
        row.maxDropPct = cmd.maxDropPct();
        row.maxRisePct = cmd.maxRisePct();
        row.minMarginPct = cmd.minMarginPct();
        row.requireApproval = cmd.requireApproval();
        row.updatedBy = cmd.operatorId();
        row.updatedAt = PriceStore.utc(now);
        if (insert) {
            guardrailMapper.insert(row);
        } else {
            // updateById 忽略 null 字段；清空阈值须显式 set null
            guardrailMapper.update(
                    null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<PriceGuardrailRow>()
                            .eq("id", row.id)
                            .set("min_price", row.minPrice)
                            .set("max_price", row.maxPrice)
                            .set("max_drop_pct", row.maxDropPct)
                            .set("max_rise_pct", row.maxRisePct)
                            .set("min_margin_pct", row.minMarginPct)
                            .set("require_approval", row.requireApproval)
                            .set("updated_by", row.updatedBy)
                            .set("updated_at", row.updatedAt));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<GuardrailView> listGuardrails() {
        return guardrails.rows().stream()
                .map(r -> new GuardrailView(
                        r.id,
                        GuardrailScope.valueOf(r.scope),
                        r.scopeId,
                        r.minPrice == null ? null : Money.of(r.minPrice, SiteContext.currency()),
                        r.maxPrice == null ? null : Money.of(r.maxPrice, SiteContext.currency()),
                        r.maxDropPct,
                        r.maxRisePct,
                        r.minMarginPct,
                        Boolean.TRUE.equals(r.requireApproval),
                        r.updatedBy,
                        PriceStore.instant(r.updatedAt)))
                .toList();
    }

    @Override
    @Transactional
    public void verifyMsrp(long priceId, long operatorId, boolean verified, String reason) {
        OfferPriceRow row = prices.selectById(priceId);
        if (row == null || !PriceType.MSRP.name().equals(row.priceType)) {
            throw new BizException(PriceError.PRICE_NOT_FOUND);
        }
        if (!MsrpVerifyStatus.PENDING.name().equals(row.msrpVerifyStatus)
                || PriceStatus.CANCELED.name().equals(row.status)) {
            throw new BizException(PriceError.PRICE_STATE);
        }
        Instant now = clock.instant();
        if (!verified) {
            if (reason == null || reason.isBlank()) {
                throw new BizException(PriceError.PRICE_REASON_REQUIRED);
            }
            store.update(
                    row,
                    now,
                    w -> w.set("msrp_verify_status", MsrpVerifyStatus.REJECTED.name())
                            .set("status", PriceStatus.EXPIRED.name())
                            .set("approved_by", operatorId));
            return;
        }
        List<OfferPriceRow> current = store.rows(row.offerId, now);
        Money previous = EffectivePriceResolver.verifiedMsrp(PriceStore.toLines(current), now)
                .map(PriceLine::amount)
                .orElse(null);
        for (OfferPriceRow r : current) {
            if (!r.id.equals(row.id)
                    && PriceType.MSRP.name().equals(r.priceType)
                    && MsrpVerifyStatus.VERIFIED.name().equals(r.msrpVerifyStatus)) {
                store.update(
                        r, now, w -> w.set("status", PriceStatus.EXPIRED.name()).set("end_at", PriceStore.utc(now)));
            }
        }
        store.update(
                row,
                now,
                w -> w.set("msrp_verify_status", MsrpVerifyStatus.VERIFIED.name())
                        .set("status", PriceStatus.ACTIVE.name())
                        .set("start_at", PriceStore.utc(now))
                        .set("end_at", PriceStore.utc(now.plus(MSRP_VALIDITY)))
                        .set("approved_by", operatorId));
        writer.recordEffective(
                row.offerId,
                row.productId,
                row.sellerId,
                PriceType.MSRP,
                previous,
                PriceStore.money(row.amount, row.currency),
                now,
                ChangeSource.FORM,
                null,
                operatorId,
                "MSRP verified",
                now);
    }

    /**
     * 划线价证据（后台，只读）：区间缺省为截至今天（站点业务日）的 90 天，最长 366 天。返回当前生效的划线价与类型、参考价、
     * 各条未取消的 MSRP 及核验状态（核验通过的带生效区间），以及区间内每日的成交价、常规价、是否促销、是否在架与销量。
     */
    @Override
    @Transactional(readOnly = true)
    public StrikeEvidenceView getStrikeEvidence(long offerId, LocalDate from, LocalDate to) {
        Instant now = clock.instant();
        LocalDate end = to == null ? DailyPriceCalculator.bizDateOf(now) : to;
        LocalDate start = from == null ? end.minusDays(89) : from;
        if (start.isAfter(end) || ChronoUnit.DAYS.between(start, end) > 366) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.dateRange"));
        }
        List<OfferPriceRow> all = prices.selectList(new QueryWrapper<OfferPriceRow>()
                .eq("offer_id", offerId)
                .orderByDesc("created_at")
                .orderByDesc("id"));
        PricedOffer offer = offers.find(List.of(offerId)).get(offerId);
        if (offer == null && all.isEmpty()) {
            throw new BizException(PriceError.PRICE_OFFER_NOT_FOUND);
        }
        long productId = offer != null && offer.productId() != null ? offer.productId() : all.getFirst().productId;
        List<PriceLine> lines = PriceStore.toLines(all);
        Optional<EffectivePrice> current = EffectivePriceResolver.resolve(
                offerId, productId, lines, store.references(List.of(offerId)).get(offerId), 0, now);
        List<MsrpEvidenceView> msrp = all.stream()
                .filter(r -> PriceType.MSRP.name().equals(r.priceType)
                        && !PriceStatus.CANCELED.name().equals(r.status))
                .map(r -> new MsrpEvidenceView(
                        r.id,
                        PriceStore.money(r.amount, r.currency),
                        r.evidenceRef,
                        r.msrpVerifyStatus,
                        r.approvedBy,
                        MsrpVerifyStatus.VERIFIED.name().equals(r.msrpVerifyStatus)
                                ? PriceStore.instant(r.startAt)
                                : null,
                        MsrpVerifyStatus.VERIFIED.name().equals(r.msrpVerifyStatus)
                                ? PriceStore.instant(r.endAt)
                                : null,
                        PriceStore.instant(r.createdAt)))
                .toList();
        List<PriceDailyView> days = daily
                .selectList(new QueryWrapper<PriceDailyRow>()
                        .eq("offer_id", offerId)
                        .between("biz_date", start, end)
                        .orderByAsc("biz_date"))
                .stream()
                .map(d -> new PriceDailyView(
                        d.bizDate,
                        PriceStore.money(d.effectivePrice, d.currency),
                        PriceStore.money(d.regularPrice, d.currency),
                        Boolean.TRUE.equals(d.onSale),
                        Boolean.TRUE.equals(d.onShelf),
                        d.unitsSold))
                .toList();
        return new StrikeEvidenceView(
                offerId,
                productId,
                current.map(EffectivePrice::strikePrice).orElse(null),
                current.map(EffectivePrice::strikeType).orElse(StrikeType.NONE).code(),
                PriceViews.reference(store.referenceRows(List.of(offerId)).get(offerId)),
                msrp,
                days);
    }

    private static void pct(BigDecimal v, BigDecimal max) {
        if (v != null && (v.signum() < 0 || v.compareTo(max) > 0 || v.scale() > 2)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.percentage"));
        }
    }

    private static BigDecimal amount(Money m) {
        return m == null ? null : m.amount();
    }

    private static PriceChangeRequestView requestView(PriceChangeRequestRow r) {
        return new PriceChangeRequestView(
                r.id,
                r.requestId,
                r.sellerId,
                r.offerId,
                r.productId,
                PriceType.valueOf(r.priceType),
                PriceStore.money(r.currentAmount, r.currency),
                PriceStore.money(r.newAmount, r.currency),
                PriceStore.instant(r.startAt),
                PriceStore.instant(r.endAt),
                ChangeSource.valueOf(r.source),
                PriceRequests.hits(r.guardrailHits),
                ChangeRequestStatus.valueOf(r.status),
                r.operatorId,
                r.approverId,
                r.reason,
                r.reviewReason,
                PriceStore.instant(r.createdAt));
    }
}
