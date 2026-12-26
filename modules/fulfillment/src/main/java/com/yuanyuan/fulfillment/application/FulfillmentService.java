package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.domain.DeliveryCalendar;
import com.yuanyuan.fulfillment.domain.FreightCalculator;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRow;
import com.yuanyuan.fulfillment.infrastructure.TransitMapper;
import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * FulfillmentApi 实现（迭代 2：运费与预计送达，纯计算无副作用）。
 *
 * <p>calculateFreight：每个 query 内，各行按 offer 指定模板（停用或不属于该卖家 / 配送方时改用默认模板）分组计费后相加；
 * 任一组不可配送则整组不可配送。estimateDelivery：每个仓按截单、备货天数与“服务级别 × 运费分区”时效算日期，多仓取最晚。
 */
@Service
class FulfillmentService implements FulfillmentApi {

    static final String DEFAULT_LEVEL = "STANDARD";
    static final ZoneId FALLBACK_ZONE = SiteContext.businessZone();
    static final BigDecimal OZ_PER_LB = BigDecimal.valueOf(16);
    /** 时效表缺行时的兜底（最慢分区的公布时效）。 */
    static final int FALLBACK_MIN_DAYS = 5;

    static final int FALLBACK_MAX_DAYS = 8;
    /** 中国站没配“仓到省份时效”的省份用的缺省区间（自然日，cn-#99）。 */
    static final String CN_MIN_DAYS_CONFIG = "fulfillment.cn-transit.default-min-days";

    static final String CN_MAX_DAYS_CONFIG = "fulfillment.cn-transit.default-max-days";
    /** 中国站非工作日在 carrier_holiday 里的承运商代码（'*' 是美国节假日，中国站不用）。 */
    static final String CN_HOLIDAYS = "CN";

    static final String US_HOLIDAYS = "*";

    private final FreightTemplates templates;
    private final TransitMapper transit;
    private final ShippingZoneQueryApi zones;
    private final Clock clock;
    private final FulfillCreator creator;
    private final DeliveryControl control;
    private final DeliveryQueries queries;
    private final ReturnService returns;
    private final LabelService labels;
    private final VirtualRefunds virtual;
    private final SysConfig config;
    private final CarrierDeliveryTimes carrierTimes;

    FulfillmentService(
            FreightTemplates templates,
            TransitMapper transit,
            ShippingZoneQueryApi zones,
            Clock clock,
            FulfillCreator creator,
            DeliveryControl control,
            DeliveryQueries queries,
            ReturnService returns,
            LabelService labels,
            VirtualRefunds virtual,
            SysConfig config,
            CarrierDeliveryTimes carrierTimes) {
        this.templates = templates;
        this.transit = transit;
        this.zones = zones;
        this.clock = clock;
        this.creator = creator;
        this.control = control;
        this.queries = queries;
        this.returns = returns;
        this.labels = labels;
        this.virtual = virtual;
        this.config = config;
        this.carrierTimes = carrierTimes;
    }

    // ---------------- 迭代 3：实物履约（切片 1） ----------------

    @Override
    public AddressCheckView verifyAddress(PostalAddressDto address) {
        if (address == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return labels.verifyView(address);
    }

    @Override
    public FulfillmentView fulfill(FulfillCommand cmd) {
        return creator.fulfill(cmd);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeliveryView> listDeliveries(String orderNo) {
        return queries.listDeliveries(orderNo);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PackageView> listPackages(String orderNo) {
        return queries.listPackages(orderNo);
    }

    @Override
    public boolean checkAddressModifiable(String orderNo) {
        return control.modifiable(orderNo);
    }

    @Override
    public UpdateReceiverResult updateReceiver(UpdateReceiverCommand cmd) {
        return control.updateReceiver(cmd);
    }

    @Override
    public InterceptResultView interceptDelivery(InterceptCommand cmd) {
        com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow fo = virtual.virtualOrder(cmd.orderNo());
        if (fo != null) {
            // 虚拟子单没有发货单：未发放前取消即停止发放（迭代 5 切片 5A）
            return virtual.intercept(fo, cmd);
        }
        return control.intercept(cmd);
    }

    // ---------------- 迭代 5 切片 5A：虚拟商品 ----------------

    @Override
    @Transactional(readOnly = true)
    public RefundQuoteView quoteRefund(QuoteRefundQuery query) {
        return virtual.quote(query);
    }

    @Override
    public RefundQuoteView freezeForRefund(FreezeCommand cmd) {
        return virtual.freeze(cmd);
    }

    @Override
    public void revoke(RevokeCommand cmd) {
        virtual.revoke(cmd);
    }

    @Override
    public void unfreeze(String aftersaleNo) {
        virtual.unfreeze(aftersaleNo);
    }

    @Override
    @Transactional(readOnly = true)
    public VirtualOrderState virtualState(String orderNo) {
        return virtual.state(orderNo);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, Integer> credentialAvailability(List<Long> offerIds) {
        return virtual.availability(offerIds);
    }

    @Override
    public void holdDelivery(String aftersaleNo, String orderNo, List<Long> itemIds) {
        control.hold(aftersaleNo, orderNo, itemIds);
    }

    @Override
    public void releaseDelivery(String aftersaleNo, String orderNo) {
        control.release(aftersaleNo, orderNo);
    }

    @Override
    public ReshipView createReshipDelivery(ReshipCommand cmd) {
        return control.reship(cmd);
    }

    @Override
    public ReturnLabelView createReturnLabel(CreateReturnLabelCommand cmd) {
        return returns.createReturnLabel(cmd);
    }

    @Override
    public void trackReturn(TrackReturnCommand cmd) {
        returns.trackReturn(cmd);
    }

    @Override
    public void voidReturnLabel(String aftersaleNo) {
        returns.voidReturnLabel(aftersaleNo);
    }

    @Override
    public void recordClaim(ClaimCommand cmd) {
        returns.recordClaim(cmd);
    }

    // ---------------- 迭代 2：运费与预计送达 ----------------

    @Override
    @Transactional(readOnly = true)
    public List<FreightQuote> calculateFreight(List<FreightQuery> queries) {
        if (queries == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        List<FreightQuote> result = new ArrayList<>();
        for (FreightQuery q : queries) {
            result.add(quote(q));
        }
        return result;
    }

    private FreightQuote quote(FreightQuery q) {
        DeliveryBy deliveryBy = DeliveryBy.orPlatform(q.deliveryBy());
        String level = q.serviceLevel() == null || q.serviceLevel().isBlank() ? DEFAULT_LEVEL : q.serviceLevel();
        String state = q.shipToState() != null && !q.shipToState().isBlank()
                ? q.shipToState().trim().toUpperCase(Locale.ROOT)
                : zones.stateOfZip(q.shipToZip());
        List<FreightLine> lines = q.lines() == null ? List.of() : q.lines();
        Map<Long, List<FreightCalculator.Item>> byTemplate = new LinkedHashMap<>();
        Map<Long, FreightTemplateRow> rows = new LinkedHashMap<>();
        for (FreightLine l : lines) {
            if (l.quantity() == null || !l.quantity().isPositive()) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.quantityMustBePositive"));
            }
            FreightTemplateRow t = templates.resolve(q.sellerId(), deliveryBy, l.freightTemplateId());
            if (t == null) {
                return FreightQuote.undeliverable(
                        q.queryKey(),
                        q.sellerId(),
                        UndeliverableReason.NO_FREIGHT_TEMPLATE,
                        UndeliverableReason.NO_FREIGHT_TEMPLATE.text(null));
            }
            rows.putIfAbsent(t.id, t);
            byTemplate
                    .computeIfAbsent(t.id, k -> new ArrayList<>())
                    .add(new FreightCalculator.Item(l.quantity().value(), weightOz(l)));
        }
        BigDecimal total = BigDecimal.ZERO;
        for (Map.Entry<Long, List<FreightCalculator.Item>> e : byTemplate.entrySet()) {
            FreightCalculator.Template model = templates.model(rows.get(e.getKey()));
            FreightCalculator.Result r = SiteContext.chinaSite()
                    ? FreightCalculator.chargeByGrams(model, level, state, q.shipToRegionCode(), e.getValue())
                    : FreightCalculator.charge(model, level, state, q.shipToRegionCode(), e.getValue());
            if (!r.deliverable()) {
                return FreightQuote.undeliverable(q.queryKey(), q.sellerId(), r.reason(), r.reasonText());
            }
            total = total.add(r.fee());
        }
        return new FreightQuote(q.queryKey(), q.sellerId(), true, Money.of(total, SiteContext.currency()), null);
    }

    static BigDecimal weightOz(FreightLine l) {
        if (l.weightOz() != null) {
            return l.weightOz();
        }
        return l.weightLb() == null ? null : l.weightLb().multiply(OZ_PER_LB);
    }

    /** 不开事务：中国站可能向承运商发一次请求（{@link CarrierDeliveryTimes}），期间不占数据库连接。 */
    @Override
    public DeliveryEstimate estimateDelivery(EstimateDeliveryQuery query) {
        if (query == null || query.warehouses() == null || query.warehouses().isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.atLeastOneWarehouseIs"));
        }
        Instant orderTime = query.orderTime() == null ? clock.instant() : query.orderTime();
        String level =
                query.serviceLevel() == null || query.serviceLevel().isBlank() ? DEFAULT_LEVEL : query.serviceLevel();
        LocalDate base = LocalDate.ofInstant(orderTime, ZoneOffset.UTC);
        boolean china = SiteContext.chinaSite();
        Set<LocalDate> holidays = new HashSet<>(
                transit.holidays(china ? CN_HOLIDAYS : US_HOLIDAYS, base.minusDays(2), base.plusDays(90)));
        CarrierDeliveryTimes.Lookup carrier =
                china ? carrierTimes.lookup(query.shipToRegionCode()) : CarrierDeliveryTimes.NONE;
        String carrierCode = null;
        boolean allFromCarrier = true;
        DeliveryCalendar.Estimate worst = null;
        boolean allBeforeCutoff = true;
        for (EstimateWarehouse w : query.warehouses()) {
            if (china) {
                DeliveryCalendar.Estimate e = chinaEstimate(w, query.shipToRegionCode(), orderTime, holidays);
                CarrierDeliveryTimes.Window t = carrier.find(w, e.shipBy()).orElse(null);
                if (t == null) {
                    allFromCarrier = false;
                } else {
                    // 发货日与截单仍按平台口径，只把在途换成承运商给的日期
                    carrierCode = t.carrierCode();
                    e = new DeliveryCalendar.Estimate(e.shipBy(), t.earliest(), t.latest(), e.beforeCutoff());
                }
                allBeforeCutoff &= e.beforeCutoff();
                worst = worst == null ? e : later(worst, e);
                continue;
            }
            int zone = zones.zone(w.originZip(), query.shipToZip());
            TransitMapper.TransitRow t = transit.transit(level, zone);
            if (t == null) {
                t = transit.transit(level, 9);
            }
            int min = t == null ? FALLBACK_MIN_DAYS : t.minDays;
            int max = t == null ? FALLBACK_MAX_DAYS : t.maxDays;
            DeliveryCalendar.Estimate e = DeliveryCalendar.estimate(
                    orderTime, zoneOf(w.timezone()), w.cutoffTime(), w.handlingDays(), min, max, holidays);
            allBeforeCutoff &= e.beforeCutoff();
            worst = worst == null ? e : later(worst, e);
        }
        return new DeliveryEstimate(
                worst.shipBy(), worst.earliest(), worst.latest(), allBeforeCutoff, allFromCarrier ? carrierCode : null);
    }

    /** 中国站（cn-#99）：仓到省份的时效天数为最快，再放宽一天为最慢；该省没配时用缺省区间。快递周末照常派送，在途按自然日算。 */
    private DeliveryCalendar.Estimate chinaEstimate(
            EstimateWarehouse w, String regionCode, Instant orderTime, Set<LocalDate> holidays) {
        Integer days = zones.provinceTransitDays(w.warehouseId(), regionCode);
        int min = days != null ? days : config.getInt(CN_MIN_DAYS_CONFIG, 2);
        int max = days != null ? days + 1 : config.getInt(CN_MAX_DAYS_CONFIG, 5);
        return DeliveryCalendar.estimateCalendarTransit(
                orderTime, zoneOf(w.timezone()), w.cutoffTime(), w.handlingDays(), min, max, holidays);
    }

    private static DeliveryCalendar.Estimate later(DeliveryCalendar.Estimate a, DeliveryCalendar.Estimate b) {
        return new DeliveryCalendar.Estimate(
                max(a.shipBy(), b.shipBy()), max(a.earliest(), b.earliest()), max(a.latest(), b.latest()), false);
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    static ZoneId zoneOf(String tz) {
        if (tz == null || tz.isBlank()) {
            return FALLBACK_ZONE;
        }
        try {
            return ZoneId.of(tz);
        } catch (DateTimeException e) {
            return FALLBACK_ZONE;
        }
    }
}
