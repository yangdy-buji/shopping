package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.PackageTrackingView;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.TrackingEventView;
import com.yuanyuan.fulfillment.api.DelayConsent;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi.DeliveryItemView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.DeliveryView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageItemView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageView;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.LabelFailReason;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.DeliveryOrderQuery;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.DeliveryOrderRowView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FulfillmentSettingDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackagingPresetDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShippingRuleDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShippingRulesView;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.infrastructure.CarrierRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentSettingRow;
import com.yuanyuan.fulfillment.infrastructure.PackageItemRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.PackagingPresetRow;
import com.yuanyuan.fulfillment.infrastructure.ShippingRuleRow;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventMapper;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 履约查询（发货单、包裹、物流轨迹、发货中心列表）与发货设置维护（发货规则、箱规、发货设置）。 */
@Component
class DeliveryQueries {

    static final Set<String> SERVICES = Set.of(
            "USPS_GROUND_ADVANTAGE", "USPS_PRIORITY", "USPS_EXPRESS", "UPS_GROUND", "UPS_2ND_DAY_AIR", "FEDEX_GROUND");
    static final String OPEN_HANDOVER =
            "SELECT biz_no FROM package WHERE direction = 'OUTBOUND' AND status = 'OUTBOUND'"
                    // 手工录运单号的包裹（provider 为空）由 3PL 或商家自己交给承运商，不进待交接
                    + " AND handover_batch_no IS NULL AND provider IS NOT NULL";

    private final FulfillmentStore s;
    private final TrackingEventMapper events;

    DeliveryQueries(FulfillmentStore s, TrackingEventMapper events) {
        this.s = s;
        this.events = events;
    }

    // ---------------- 内部查询 ----------------

    List<DeliveryView> listDeliveries(String orderNo) {
        List<DeliveryView> out = new ArrayList<>();
        for (DeliveryOrderRow d : s.deliveriesOf(orderNo)) {
            out.add(new DeliveryView(
                    d.deliveryNo,
                    d.orderNo,
                    d.sellerId,
                    d.warehouseId,
                    d.deliveryBy,
                    d.deliveryType,
                    DeliveryStatus.valueOf(d.status),
                    d.labelFailReason == null ? null : LabelFailReason.valueOf(d.labelFailReason),
                    d.aftersaleHold,
                    Boolean.TRUE.equals(d.riskHold),
                    d.addressVersion,
                    FulfillmentStore.instant(d.promisedShipBy),
                    FulfillmentStore.instant(d.currentShipBy),
                    DelayConsent.valueOf(d.delayConsent),
                    FulfillmentStore.instant(d.shippedAt),
                    FulfillmentStore.instant(d.deliveredAt),
                    s.items(d.deliveryNo).stream()
                            .map(i -> new DeliveryItemView(
                                    i.itemId,
                                    i.offerId,
                                    i.productId,
                                    new Quantity(i.quantity),
                                    new Quantity(i.shippedQuantity)))
                            .toList()));
        }
        return out;
    }

    List<PackageView> listPackages(String orderNo) {
        List<PackageRow> ps = s.packages.selectList(
                new QueryWrapper<PackageRow>().eq("order_no", orderNo).orderByAsc("id"));
        Map<String, List<PackageItemRow>> items =
                s.packageItems(ps.stream().map(p -> p.packageNo).toList());
        return ps.stream()
                .map(p -> new PackageView(
                        p.packageNo,
                        Direction.valueOf(p.direction),
                        p.bizNo,
                        p.carrierCode,
                        p.serviceLevel,
                        p.trackingNo,
                        PackageStatus.valueOf(p.status),
                        TrackStatus.valueOf(p.trackStatus),
                        p.latestEvent,
                        FulfillmentStore.instant(p.outboundAt),
                        FulfillmentStore.instant(p.pickedUpAt),
                        FulfillmentStore.instant(p.deliveredAt),
                        p.deliveredZip,
                        Boolean.TRUE.equals(p.signatureRequired),
                        Boolean.TRUE.equals(p.signatureObtained),
                        Boolean.TRUE.equals(p.deliveryPhoto),
                        items.getOrDefault(p.packageNo, List.of()).stream()
                                .map(i -> new PackageItemView(i.itemId, new Quantity(i.quantity)))
                                .toList()))
                .toList();
    }

    /** 买家物流：本人子单的正向包裹（不含已作废）；揽收前是否展示运单号按 show_tracking_before_pickup。 */
    List<PackageTrackingView> tracking(long buyerId, String orderNo) {
        List<DeliveryOrderRow> ds = s.deliveriesOf(orderNo).stream()
                .filter(d -> d.buyerId == buyerId)
                .toList();
        List<PackageTrackingView> out = new ArrayList<>();
        for (DeliveryOrderRow d : ds) {
            boolean showEarly = Boolean.TRUE.equals(s.setting(d.sellerId).showTrackingBeforePickup);
            List<PackageRow> ps = s.packagesOf(d.deliveryNo).stream()
                    .filter(p -> !PackageStatus.VOIDED.name().equals(p.status))
                    .toList();
            Map<String, List<PackageItemRow>> items =
                    s.packageItems(ps.stream().map(p -> p.packageNo).toList());
            for (PackageRow p : ps) {
                boolean visible = showEarly || p.pickedUpAt != null;
                CarrierRow c = s.carrier(p.carrierCode);
                List<TrackingEventView> evs = p.trackingNo == null || !visible
                        ? List.of()
                        : events
                                .selectList(new QueryWrapper<TrackingEventRow>()
                                        .eq("carrier_code", p.carrierCode)
                                        .eq("tracking_no", p.trackingNo)
                                        .orderByDesc("event_time")
                                        .last("LIMIT 100"))
                                .stream()
                                .map(e -> new TrackingEventView(
                                        FulfillmentStore.instant(e.eventTime),
                                        TrackStatus.valueOf(e.stdStatus),
                                        e.description,
                                        e.location))
                                .toList();
                out.add(new PackageTrackingView(
                        p.packageNo,
                        p.carrierCode,
                        p.carrierNameOther != null ? p.carrierNameOther : c == null ? p.carrierCode : c.name,
                        p.serviceLevel,
                        visible ? p.trackingNo : null,
                        visible ? s.trackingUrl(p.carrierCode, p.trackingNo, p.trackingUrl) : null,
                        TrackStatus.valueOf(p.trackStatus),
                        p.estDeliveryTo,
                        FulfillmentStore.instant(p.outboundAt),
                        FulfillmentStore.instant(p.deliveredAt),
                        items.getOrDefault(p.packageNo, List.of()).stream()
                                .map(i -> i.itemId)
                                .toList(),
                        evs));
            }
        }
        return out;
    }

    // ---------------- 发货中心列表 ----------------

    /** 承运商筛选值规范化：去空白、按 Locale.ROOT 转大写，再只保留大写字母、数字与下划线。 */
    static String carrierFilter(String carrierCode) {
        return carrierCode == null
                ? ""
                : carrierCode.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "");
    }

    PageResult<DeliveryOrderRowView> list(DeliveryOrderQuery q) {
        QueryWrapper<DeliveryOrderRow> w = new QueryWrapper<DeliveryOrderRow>().eq("seller_id", q.sellerId());
        applyTab(w, q.tab() == null ? "ALL" : q.tab());
        w.eq(q.warehouseId() != null, "warehouse_id", q.warehouseId());
        if (q.carrierCode() != null && !q.carrierCode().isBlank()) {
            // 参数化子查询；承运商代码先转大写再走白名单（小写输入如 usps 不再被整体删掉）
            w.apply(
                    "delivery_no IN (SELECT biz_no FROM package WHERE carrier_code = {0})",
                    carrierFilter(q.carrierCode()));
        }
        return page(w, q.keyword(), q.page());
    }

    /** 待平台复核的未出库发货单，含所有卖家（变更 iteration-5 #1082）。 */
    PageResult<DeliveryOrderRowView> listRiskHolds(String keyword, PageQuery page) {
        QueryWrapper<DeliveryOrderRow> w = new QueryWrapper<>();
        applyTab(w, "RISK_HOLD");
        return page(w, keyword, page);
    }

    /** 子单 → 未出库发货单里最早的发货期限。 */
    Map<String, Instant> shipDeadlines(long sellerId, Collection<String> orderNos) {
        if (orderNos.isEmpty()) {
            return Map.of();
        }
        return s
                .deliveries
                .selectList(new QueryWrapper<DeliveryOrderRow>()
                        .eq("seller_id", sellerId)
                        .in("order_no", orderNos)
                        .in("status", FulfillmentStore.INTERCEPTABLE)
                        .isNotNull("current_ship_by"))
                .stream()
                .collect(Collectors.toMap(
                        d -> d.orderNo,
                        d -> FulfillmentStore.instant(d.currentShipBy),
                        (a, b) -> a.isBefore(b) ? a : b));
    }

    private PageResult<DeliveryOrderRowView> page(
            QueryWrapper<DeliveryOrderRow> w, String keyword, PageQuery requested) {
        PageQuery page = requested == null ? new PageQuery(1, 20) : requested;
        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim();
            w.and(x -> x.eq("order_no", k).or().eq("delivery_no", k).or().eq("parent_order_no", k));
        }
        long total = s.deliveries.selectCount(w);
        w.orderByAsc("auto_label_at").orderByDesc("id").last("LIMIT %d, %d".formatted(page.offset(), page.size()));
        List<DeliveryOrderRow> rows = s.deliveries.selectList(w);
        // 整页批量读明细与包裹（原先逐行查询两次）
        List<String> nos = rows.stream().map(d -> d.deliveryNo).toList();
        Map<String, List<DeliveryItemRow>> itemsByDelivery = nos.isEmpty()
                ? Map.of()
                : s
                        .deliveryItems
                        .selectList(new QueryWrapper<DeliveryItemRow>()
                                .in("delivery_no", nos)
                                .orderByAsc("item_id"))
                        .stream()
                        .collect(Collectors.groupingBy(i -> i.deliveryNo));
        Map<String, List<PackageRow>> packagesByDelivery = nos.isEmpty()
                ? Map.of()
                : s
                        .packages
                        .selectList(
                                new QueryWrapper<PackageRow>().in("biz_no", nos).orderByAsc("seq"))
                        .stream()
                        .collect(Collectors.groupingBy(pk -> pk.bizNo));
        List<DeliveryOrderRowView> items = rows.stream()
                .map(d -> rowView(
                        d,
                        itemsByDelivery.getOrDefault(d.deliveryNo, List.of()),
                        packagesByDelivery.getOrDefault(d.deliveryNo, List.of())))
                .toList();
        return PageResult.of(items, total, page);
    }

    /** 发货中心页签 → 查询条件（待打单 / 打单异常 / 已打单 / 待交接 / 已发货 / 商家配送 / 超期 / 风控与拒付暂停 / 补发）。 */
    private static void applyTab(QueryWrapper<DeliveryOrderRow> w, String tab) {
        switch (tab) {
            case "PENDING_LABEL" ->
                w.eq("delivery_by", DeliveryBy.PLATFORM.name())
                        .eq("status", DeliveryStatus.PENDING_LABEL.name())
                        // 直发发货单由供应商发货，不进待打单队列（平台 SPI S6）
                        .ne("ship_mode", SupplierShipMode.SUPPLIER)
                        .isNull("label_fail_reason")
                        .isNull("aftersale_hold")
                        .eq("risk_hold", 0)
                        .isNull("dispute_hold");
            case "LABEL_FAILED" ->
                w.eq("delivery_by", DeliveryBy.PLATFORM.name())
                        .eq("status", DeliveryStatus.PENDING_LABEL.name())
                        .and(x -> x.isNotNull("label_fail_reason").or().isNotNull("aftersale_hold"));
            case "LABELED" -> w.eq("status", DeliveryStatus.LABELED.name());
            case "TO_HANDOVER" ->
                w.eq("delivery_by", DeliveryBy.PLATFORM.name()).inSql("delivery_no", OPEN_HANDOVER);
            case "SHIPPED" ->
                w.eq("delivery_by", DeliveryBy.PLATFORM.name())
                        .in(
                                "status",
                                // 含部分发货：其余数量在这里继续录运单号（iteration-5 #1053）
                                FulfillmentStore.names(
                                        DeliveryStatus.PARTIALLY_SHIPPED,
                                        DeliveryStatus.SHIPPED,
                                        DeliveryStatus.DELIVERED));
            case "TO_SHIP" ->
                w.eq("delivery_by", DeliveryBy.SELLER.name())
                        .in(
                                "status",
                                FulfillmentStore.names(
                                        DeliveryStatus.PENDING_SELLER_SHIP, DeliveryStatus.PARTIALLY_SHIPPED));
            case "OVERDUE" -> w.eq("overdue_flag", 1).in("status", FulfillmentStore.UNSHIPPED);
            case "SHIPPED_NO_PICKUP" ->
                w.eq("delivery_by", DeliveryBy.SELLER.name())
                        .eq("status", DeliveryStatus.SHIPPED.name())
                        .isNull("first_pickup_at");
            case "SELLER_SHIPPED" ->
                w.eq("delivery_by", DeliveryBy.SELLER.name())
                        .in("status", FulfillmentStore.names(DeliveryStatus.SHIPPED, DeliveryStatus.DELIVERED));
            case "RISK_HOLD" -> w.eq("risk_hold", 1).in("status", FulfillmentStore.INTERCEPTABLE);
            case "DISPUTE_HOLD" -> w.isNotNull("dispute_hold").in("status", FulfillmentStore.INTERCEPTABLE);
            case "RESHIP" -> w.eq("delivery_type", "RESHIP");
            case "ALL" -> {}
            default ->
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.unknownTab"));
        }
    }

    /** 发货中心一行：商品摘要（截断 200 字）、最近一个未作废包裹的服务与运单号、失败或暂停原因、签名 / 保价标记。 */
    private static DeliveryOrderRowView rowView(
            DeliveryOrderRow d, List<DeliveryItemRow> its, List<PackageRow> packages) {
        String summary = its.stream()
                .map(i -> i.title + " x" + i.quantity.stripTrailingZeros().toPlainString())
                .collect(Collectors.joining("; "));
        List<PackageRow> ps = packages.stream()
                .filter(p -> !PackageStatus.VOIDED.name().equals(p.status))
                .sorted(Comparator.comparing((PackageRow p) -> p.seq).reversed())
                .toList();
        PackageRow latest = ps.isEmpty() ? null : ps.getFirst();
        LabelFailReason reason = d.labelFailReason != null
                ? LabelFailReason.valueOf(d.labelFailReason)
                : d.aftersaleHold != null
                        ? LabelFailReason.AFTERSALE_HOLD
                        : Boolean.TRUE.equals(d.riskHold)
                                ? LabelFailReason.RISK_HOLD
                                : d.disputeHold != null ? LabelFailReason.DISPUTE_HOLD : null;
        return new DeliveryOrderRowView(
                d.deliveryNo,
                d.orderNo,
                d.sellerId,
                d.deliveryBy,
                d.deliveryType,
                summary.length() > 200 ? summary.substring(0, 197) + "..." : summary,
                destination(d),
                DeliveryStatus.valueOf(d.status),
                reason,
                latest == null ? null : latest.serviceLevel,
                latest == null ? null : latest.trackingNo,
                ps.stream().anyMatch(p -> Boolean.TRUE.equals(p.signatureRequired)),
                ps.stream().anyMatch(p -> p.insuredValue != null),
                Boolean.TRUE.equals(d.addressChanged),
                d.addressVersion,
                FulfillmentStore.instant(d.autoLabelAt),
                FulfillmentStore.instant(d.promisedShipBy),
                FulfillmentStore.instant(d.currentShipBy),
                d.labelFailReason == null ? null : d.labelFailDetail);
    }

    // ---------------- 发货设置 ----------------

    ShippingRulesView rules(long sellerId) {
        List<ShippingRuleDto> list = s
                .rules
                .selectList(new QueryWrapper<ShippingRuleRow>()
                        .eq("seller_id", sellerId)
                        .orderByAsc("direction")
                        .orderByAsc("priority"))
                .stream()
                .map(r -> new ShippingRuleDto(
                        r.direction,
                        r.priority,
                        r.weightMinOz,
                        r.weightMaxOz,
                        FulfillmentStore.strings(r.candidateServices),
                        r.strategy,
                        r.maxTransitDays,
                        Boolean.TRUE.equals(r.enabled),
                        FulfillmentStore.strings(r.addressTypes),
                        FulfillmentStore.strings(r.hazmatClasses),
                        r.maxLengthIn,
                        r.maxGirthIn))
                .toList();
        return new ShippingRulesView(list, s.setting(sellerId).ruleVersion);
    }

    /**
     * 整组保存卖家的配送规则（替换全部）：校验每条规则的方向、策略（FIXED / CHEAPEST）、重量区间与候选服务，且每个方向至少一条启用的规则；
     * 按 rule_version 条件更新防并发覆盖（冲突报 FUL_SETTING_CONFLICT），再删旧规则写新规则。
     */
    @Transactional
    void saveRules(long sellerId, List<ShippingRuleDto> rules, int expectedVersion) {
        if (rules == null || rules.isEmpty()) {
            throw new BizException(
                    FulfillmentError.FUL_SHIPPING_RULE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_SHIPPING_RULE_INVALID, "atLeastOneRuleIs"));
        }
        for (ShippingRuleDto r : rules) {
            boolean ok = FulfillmentStore.names(Direction.values()).contains(r.direction())
                    && Set.of("FIXED", "CHEAPEST").contains(r.strategy())
                    && r.weightMinOz() != null
                    && r.weightMaxOz() != null
                    && r.weightMinOz().signum() >= 0
                    && r.weightMinOz().compareTo(r.weightMaxOz()) < 0
                    && r.candidateServices() != null
                    && !r.candidateServices().isEmpty()
                    && SERVICES.containsAll(r.candidateServices());
            if (!ok) {
                throw new BizException(FulfillmentError.FUL_SHIPPING_RULE_INVALID);
            }
        }
        for (Direction dir : Direction.values()) {
            boolean any = rules.stream().anyMatch(r -> dir.name().equals(r.direction()) && r.enabled());
            if (!any) {
                throw new BizException(
                        FulfillmentError.FUL_SHIPPING_RULE_INVALID,
                        MessageText.variant(FulfillmentError.FUL_SHIPPING_RULE_INVALID, "eachDirectionNeedsAnEnabled"));
            }
        }
        ensureSetting(sellerId);
        int n = s.settings.update(
                null,
                new UpdateWrapper<FulfillmentSettingRow>()
                        .setSql("rule_version = rule_version + 1")
                        .set("updated_at", s.nowLdt())
                        .eq("seller_id", sellerId)
                        .eq("rule_version", expectedVersion));
        if (n == 0) {
            throw new BizException(FulfillmentError.FUL_SETTING_CONFLICT);
        }
        s.rules.delete(new QueryWrapper<ShippingRuleRow>().eq("seller_id", sellerId));
        for (ShippingRuleDto r : rules) {
            ShippingRuleRow row = new ShippingRuleRow();
            row.id = s.ids.nextId();
            row.sellerId = sellerId;
            row.priority = r.priority();
            row.direction = r.direction();
            row.weightMinOz = r.weightMinOz();
            row.weightMaxOz = r.weightMaxOz();
            row.addressTypes = FulfillmentStore.json(
                    r.addressTypes() == null || r.addressTypes().isEmpty() ? null : r.addressTypes());
            row.hazmatClasses = FulfillmentStore.json(
                    r.hazmatClasses() == null || r.hazmatClasses().isEmpty() ? null : r.hazmatClasses());
            row.maxLengthIn = r.maxLengthIn();
            row.maxGirthIn = r.maxGirthIn();
            row.candidateServices = FulfillmentStore.json(r.candidateServices());
            row.strategy = r.strategy();
            row.maxTransitDays = r.maxTransitDays();
            row.enabled = r.enabled();
            row.version = 0;
            row.updatedAt = s.nowLdt();
            s.rules.insert(row);
        }
    }

    List<PackagingPresetDto> presets(long sellerId) {
        return s
                .presets
                .selectList(new QueryWrapper<PackagingPresetRow>()
                        .eq("seller_id", sellerId)
                        .orderByAsc("id"))
                .stream()
                .map(p -> new PackagingPresetDto(
                        p.code,
                        p.name,
                        p.lengthIn,
                        p.widthIn,
                        p.heightIn,
                        p.tareWeightOz,
                        p.maxWeightOz,
                        Boolean.TRUE.equals(p.enabled)))
                .toList();
    }

    @Transactional
    void savePresets(long sellerId, List<PackagingPresetDto> presets) {
        if (presets == null || presets.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.atLeastOneBoxSize"));
        }
        for (PackagingPresetDto p : presets) {
            if (p.code() == null
                    || p.code().isBlank()
                    || invalidDims(p.lengthIn(), p.widthIn(), p.heightIn())
                    || p.tareWeightOz() == null
                    || p.tareWeightOz().signum() < 0) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.boxSizeIsInvalid"));
            }
        }
        s.presets.delete(new QueryWrapper<PackagingPresetRow>().eq("seller_id", sellerId));
        for (PackagingPresetDto p : presets) {
            PackagingPresetRow r = new PackagingPresetRow();
            r.id = s.ids.nextId();
            r.sellerId = sellerId;
            r.code = p.code().trim();
            r.name = p.name() == null ? p.code() : p.name();
            r.lengthIn = p.lengthIn();
            r.widthIn = p.widthIn();
            r.heightIn = p.heightIn();
            r.tareWeightOz = p.tareWeightOz();
            r.maxWeightOz = p.maxWeightOz();
            r.enabled = p.enabled();
            s.presets.insert(r);
        }
    }

    private static boolean invalidDims(BigDecimal... vs) {
        for (BigDecimal v : vs) {
            if (v == null || v.signum() <= 0) {
                return true;
            }
        }
        return false;
    }

    FulfillmentSettingDto setting(long sellerId) {
        FulfillmentSettingRow r = s.setting(sellerId);
        return new FulfillmentSettingDto(
                sellerId,
                Boolean.TRUE.equals(r.autoLabelEnabled),
                r.coolingMinutes,
                r.labelMode,
                r.shipTrigger,
                Boolean.TRUE.equals(r.showTrackingBeforePickup),
                Boolean.TRUE.equals(r.courierPickupEnabled),
                r.version,
                null);
    }

    @Transactional
    void saveSetting(FulfillmentSettingDto d) {
        if (d.coolingMinutes() < 0 || d.coolingMinutes() > 1440) {
            // 冷静期越界单独提示范围（变更 iteration-5 #793：后台不再钳位，越界值到达这里）
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.coolingMinutesRange"));
        }
        if (!Set.of("PER_ORDER", "BATCH_AT_CUTOFF").contains(d.labelMode())
                || !Set.of("SCAN", "FIRST_PICKUP", "EITHER").contains(d.shipTrigger())) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.settingIsInvalid"));
        }
        ensureSetting(d.sellerId());
        int n = s.settings.update(
                null,
                new UpdateWrapper<FulfillmentSettingRow>()
                        .set("auto_label_enabled", d.autoLabelEnabled())
                        .set("cooling_minutes", d.coolingMinutes())
                        .set("label_mode", d.labelMode())
                        .set("ship_trigger", d.shipTrigger())
                        .set("show_tracking_before_pickup", d.showTrackingBeforePickup())
                        // 旧页面不带这个字段：保持原值（cn-#119）
                        .set(d.courierPickupEnabled() != null, "courier_pickup_enabled", d.courierPickupEnabled())
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("seller_id", d.sellerId())
                        .eq("version", d.expectedVersion()));
        if (n == 0) {
            throw new BizException(FulfillmentError.FUL_SETTING_CONFLICT);
        }
    }

    private void ensureSetting(long sellerId) {
        if (s.settings.selectById(sellerId) == null) {
            FulfillmentSettingRow r = s.setting(sellerId);
            r.updatedAt = s.nowLdt();
            try {
                s.settings.insert(r);
            } catch (org.springframework.dao.DuplicateKeyException ignored) {
                // 并发创建
            }
        }
    }

    /** 列表的目的地：美国 “City, ST”；中国（cn-#24）“省 市 区”（直辖市省市同名只写一次）。 */
    static String destination(DeliveryOrderRow d) {
        if (d.receiverProvince != null && !d.receiverProvince.isBlank()) {
            StringBuilder sb = new StringBuilder(d.receiverProvince);
            if (d.receiverCity != null && !d.receiverCity.isBlank() && !d.receiverCity.equals(d.receiverProvince)) {
                sb.append(' ').append(d.receiverCity);
            }
            if (d.receiverDistrict != null && !d.receiverDistrict.isBlank()) {
                sb.append(' ').append(d.receiverDistrict);
            }
            return sb.toString();
        }
        return (d.receiverCity == null || d.receiverCity.isBlank() ? "" : d.receiverCity + ", ") + d.receiverState;
    }
}
