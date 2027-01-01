package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.fulfillment.api.DelayConsent;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.domain.DelayNoticeStatus;
import com.yuanyuan.fulfillment.domain.FulfillmentOrderStatus;
import com.yuanyuan.fulfillment.domain.PickupCheckStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentSettingRow;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 建履约单（FulfillmentApi.fulfill，变更 iteration-3 #10）：在交易支付成功推进的同一事务内调用，只写库、不发外部请求。
 * 按库存分配（getAllocations）每仓一张发货单（实物行与赠品行；服务子行另建 SERVICE_APPOINTMENT 履约单与工单，见 WorkOrderCreator.createFor）。平台配送：auto_label_at = 支付时间 + 冷静期
 * （BATCH_AT_CUTOFF 为冷静期后的下一个仓库截单时间；自动打单关闭时为空，进人工队列）；商家配送：PENDING_SELLER_SHIP，不自动打单。
 * 幂等键 (orderNo, periodNo, fulfillmentType)：重复调用返回已建结果。
 */
@Component
@com.yuanyuan.spi.ext.Extension(point = FulfillmentHandler.class, match = "*", priority = 1000)
class FulfillCreator extends PlatformExtension implements FulfillmentHandler {

    static final Set<String> INACTIVE_ALLOCATION = Set.of("RELEASED", "REALLOCATED");
    /** 没有承诺发货时间时按 FTC 30 天上限。 */
    static final Duration NO_PROMISE = Duration.ofDays(30);

    private final FulfillmentStore s;
    private final FulfillmentItemMapper fulfillmentItems;
    private final StockApi stock;
    private final WorkOrderCreator workOrderCreator;
    private final ExtensionExecutor extensions;
    private final PickupDesk pickups;
    private final InstantDesk instants;

    FulfillCreator(
            FulfillmentStore s,
            FulfillmentItemMapper fulfillmentItems,
            StockApi stock,
            WorkOrderCreator workOrderCreator,
            ExtensionExecutor extensions,
            PickupDesk pickups,
            InstantDesk instants) {
        this.s = s;
        this.fulfillmentItems = fulfillmentItems;
        this.stock = stock;
        this.workOrderCreator = workOrderCreator;
        this.extensions = extensions;
        this.pickups = pickups;
        this.instants = instants;
    }

    @Transactional
    FulfillmentView fulfill(FulfillCommand cmd) {
        validate(cmd);
        FulfillmentType type = FulfillmentType.orPhysical(cmd.fulfillmentType());
        FulfillmentOrderRow existing = s.orders.selectOne(new QueryWrapper<FulfillmentOrderRow>()
                .eq("order_no", cmd.orderNo())
                .eq("period_no", cmd.periodNo())
                .eq("fulfillment_type", type.name()));
        if (existing != null) {
            return view(existing);
        }
        return extensions
                .first(FulfillmentHandler.class, context(cmd, type), h -> h.handle(cmd, type))
                .orElseThrow();
    }

    /**
     * 选择处理器用的上下文：行快照（标签与属性同表）+ 订单参数 + 履约类型；业务身份取建单命令带入的子单身份（平台 SPI 计划 A5），
     * 存量为空时按商家与履约类型推算。
     */
    private static BizContext context(FulfillCommand cmd, FulfillmentType type) {
        ExtFacts facts = ExtFacts.of(identity(cmd, type))
                .documentNo(cmd.orderNo())
                .entityTags(cmd.orderExtAttrs() == null ? Map.of() : cmd.orderExtAttrs())
                .seller(cmd.sellerId())
                .fulfillment(type.name());
        for (FulfillmentLineDto l : cmd.lines()) {
            Map<String, String> line = l.extAttrs() == null ? Map.of() : l.extAttrs();
            facts.lineTags(line).lineAttrs(line);
        }
        return facts.build();
    }

    private static BizIdentity identity(FulfillCommand cmd, FulfillmentType type) {
        return BizIdentityApi.forExtensions(cmd.bizCode(), cmd.sellerId(), type);
    }

    /** 默认处理器：实物履约（发货单、库存分配、作业指引）。 */
    @Override
    public FulfillmentView handle(FulfillCommand cmd, FulfillmentType type) {
        requireShipTo(cmd);
        List<FulfillmentLineDto> goods = cmd.lines().stream()
                .filter(l -> !"SERVICE".equals(l.itemType()))
                .toList();
        Map<Long, List<AllocationView>> byWarehouse = allocationsByWarehouse(cmd, goods);
        Instant now = s.now();
        Instant paidAt = cmd.paidAt() == null ? now : cmd.paidAt();
        DeliveryBy deliveryBy = DeliveryBy.orPlatform(cmd.deliveryBy());
        FulfillmentSettingRow setting = s.setting(cmd.sellerId());
        // 送装一体 / 送货升级：主商品由服务方到仓提货（迭代 6 切片 6A）；拆单已按 SHIP_MODE 分开，整张发货单都是 PROVIDER_DELIVERY
        boolean providerDelivery = cmd.lines().stream()
                .anyMatch(l -> l.service() != null
                        && ServiceType.valueOf(l.service().serviceType()).deliveredByProvider());

        FulfillmentOrderRow fo = insertOrder(cmd, type, deliveryBy, now);
        Map<Long, FulfillmentLineDto> lineById = new LinkedHashMap<>();
        goods.forEach(l -> lineById.put(l.itemId(), l));
        byte[] receiver = s.encrypt(cmd.shipTo(), cmd.buyerEmail());
        Instant promised = cmd.promisedShipBy() == null ? paidAt.plus(NO_PROMISE) : cmd.promisedShipBy();
        // 自提、即时配送与送装按约定的时间备货，不套发货期限
        if (SiteContext.chinaSite() && cmd.pickup() == null && cmd.instant() == null && !providerDelivery) {
            promised = ChinaShipDeadline.cap(promised, paidAt, ChinaShipDeadline.hours(s.config));
        }
        String remark = cmd.orderExtAttrs() == null ? null : cmd.orderExtAttrs().get("plat.delivery_note");
        List<String> deliveryNos = new ArrayList<>();
        for (Map.Entry<Long, List<AllocationView>> e : byWarehouse.entrySet()) {
            AllocationView first = e.getValue().getFirst();
            DeliveryOrderRow d = newDelivery(
                    cmd,
                    fo.fulfillmentNo,
                    e.getKey(),
                    deliveryBy,
                    setting,
                    receiver,
                    paidAt,
                    promised,
                    remark,
                    first,
                    now);
            if (SupplierShipMode.isSupplierWarehouse(first.warehouse())) {
                // 直发（平台 SPI S6）：分到供应商虚拟仓的发货单由供应链下采购单，不打面单、不生成拣货指示；
                // auto_label_at 作为交接时间 = 支付 + 冷静期（不受自动打单开关与截单批次影响），由 fulfillment.supplier-handoff 扫描
                d.shipMode = SupplierShipMode.SUPPLIER;
                d.autoLabelAt = s.ldt(SupplierShipMode.handoffAt(setting, paidAt));
            } else {
                d.workInstructions = workInstructions(identity(cmd, type), e.getValue(), lineById, cmd.orderExtAttrs());
            }
            if (providerDelivery) {
                d.shipMode = WorkOrderStore.PROVIDER_DELIVERY;
                d.status = DeliveryStatus.PENDING_PROVIDER_PICKUP.name();
                d.autoLabelAt = null;
            }
            if (cmd.pickup() != null) {
                // 到店自提（cn-#144）：不打面单，等店员备好
                d.shipMode = PickupDesk.SHIP_MODE;
                d.status = DeliveryStatus.PENDING_PICKUP_PREP.name();
                d.autoLabelAt = null;
            }
            if (cmd.instant() != null) {
                // 同城即时配送（cn-#170）：不打面单，门店备好后叫骑手
                d.shipMode = InstantDesk.SHIP_MODE;
                d.status = DeliveryStatus.PENDING_INSTANT_PREP.name();
                d.autoLabelAt = null;
            }
            s.deliveries.insert(d);
            if (cmd.pickup() != null) {
                pickups.create(cmd, d, paidAt, now);
            }
            if (cmd.instant() != null) {
                instants.create(cmd, d, now);
            }
            Map<Long, BigDecimal> qty = new LinkedHashMap<>();
            for (AllocationView a : e.getValue()) {
                qty.merge(a.itemId(), a.quantity().value(), BigDecimal::add);
            }
            for (Map.Entry<Long, BigDecimal> q : qty.entrySet()) {
                FulfillmentLineDto l = lineById.get(q.getKey());
                if (l == null) {
                    continue;
                }
                insertItem(d.deliveryNo, l, q.getValue());
            }
            deliveryNos.add(d.deliveryNo);
        }
        workOrderCreator.createFor(cmd, providerDelivery ? deliveryNos : List.of(), receiver);
        return new FulfillmentView(fo.fulfillmentNo, fo.orderNo, fo.periodNo, type, fo.status, deliveryNos);
    }

    /** 库存分配按仓分组（每个仓一张发货单）；已释放 / 改派走的分配不计。有实物行却没有分配说明支付推进早于扣减，拒绝建单。 */
    private Map<Long, List<AllocationView>> allocationsByWarehouse(FulfillCommand cmd, List<FulfillmentLineDto> goods) {
        Map<Long, List<AllocationView>> byWarehouse = new LinkedHashMap<>();
        for (AllocationView a : stock.getAllocations(cmd.orderNo())) {
            if (!INACTIVE_ALLOCATION.contains(a.status())) {
                byWarehouse
                        .computeIfAbsent(a.warehouse().id(), k -> new ArrayList<>())
                        .add(a);
            }
        }
        if (byWarehouse.isEmpty() && !goods.isEmpty()) {
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "noAllocation", cmd.orderNo()));
        }
        return byWarehouse;
    }

    private FulfillmentOrderRow insertOrder(
            FulfillCommand cmd, FulfillmentType type, DeliveryBy deliveryBy, Instant now) {
        FulfillmentOrderRow fo = new FulfillmentOrderRow();
        fo.id = s.ids.nextId();
        fo.fulfillmentNo = "FO" + fo.id;
        fo.orderNo = cmd.orderNo();
        fo.parentOrderNo = cmd.parentOrderNo();
        fo.bizCode = cmd.bizCode();
        fo.sellerId = cmd.sellerId();
        fo.buyerId = cmd.buyerId();
        fo.fulfillmentType = type;
        fo.periodNo = cmd.periodNo();
        fo.deliveryBy = deliveryBy;
        fo.status = FulfillmentOrderStatus.IN_PROGRESS.name();
        fo.version = 0;
        fo.createdAt = s.ldt(now);
        fo.updatedAt = fo.createdAt;
        s.orders.insert(fo);
        for (FulfillmentLineDto l : cmd.lines()) {
            if ("SERVICE".equals(l.itemType())) {
                continue; // 服务行进 SERVICE_APPOINTMENT 履约单（WorkOrderCreator.createFor）
            }
            FulfillmentItemRow i = new FulfillmentItemRow();
            i.id = s.ids.nextId();
            i.fulfillmentNo = fo.fulfillmentNo;
            i.itemId = l.itemId();
            i.offerId = l.offerId();
            i.productId = l.productId();
            i.itemType = l.itemType() == null ? "GOODS" : l.itemType();
            i.parentItemId = l.parentItemId();
            i.quantity = l.quantity().value();
            fulfillmentItems.insert(i);
        }
        return fo;
    }

    /**
     * 一个仓的正向发货单：平台配送待打单（开启自动打单时按冷静期 / 截单批次算 auto_label_at），商家配送待商家发货；
     * 收件人整体加密存快照，只留邮编、州、城市明文用于列表与分区（日志与事件不含个人信息）。
     */
    private DeliveryOrderRow newDelivery(
            FulfillCommand cmd,
            String fulfillmentNo,
            long warehouseId,
            DeliveryBy deliveryBy,
            FulfillmentSettingRow setting,
            byte[] receiver,
            Instant paidAt,
            Instant promised,
            String remark,
            AllocationView first,
            Instant now) {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.id = s.ids.nextId();
        d.deliveryNo = s.nextDeliveryNo();
        d.fulfillmentNo = fulfillmentNo;
        d.orderNo = cmd.orderNo();
        d.parentOrderNo = cmd.parentOrderNo();
        d.bizCode = cmd.bizCode();
        d.sellerId = cmd.sellerId();
        d.buyerId = cmd.buyerId();
        d.warehouseId = warehouseId;
        d.shipFromAddressId = s.shipFromId(warehouseId);
        d.shipMode = "CARRIER";
        d.deliveryBy = deliveryBy;
        d.deliveryType = "NORMAL";
        d.seq = 1;
        d.splitByReallocation = false;
        d.status = deliveryBy == DeliveryBy.SELLER
                ? DeliveryStatus.PENDING_SELLER_SHIP.name()
                : DeliveryStatus.PENDING_LABEL.name();
        d.receiverSnapshot = receiver;
        FulfillmentStore.ReceiverColumns.of(cmd.shipTo()).applyTo(d);
        d.addressVersion = cmd.addressVersion() <= 0 ? 1 : cmd.addressVersion();
        d.addressChanged = false;
        // 测试单先不采购、不打单，等运营在“待复核”里放行（与改地址复核同一开关，变更 iteration-5 #1056）
        d.riskHold = ExtAudience.isTest(cmd.orderExtAttrs());
        d.autoLabelAt = deliveryBy == DeliveryBy.SELLER || !Boolean.TRUE.equals(setting.autoLabelEnabled)
                ? null
                : s.ldt(autoLabelAt(setting, paidAt, first.warehouse()));
        d.labelAttempts = 0;
        d.shipRemark = remark == null || remark.isBlank() ? null : remark.trim();
        d.promisedShipBy = s.ldt(promised);
        d.currentShipBy = d.promisedShipBy;
        d.promisedDeliveryLatest = s.ldt(cmd.promisedDeliveryLatest());
        d.delayNoticeStatus = DelayNoticeStatus.NONE.name();
        d.delaySeq = 0;
        d.delayConsent = DelayConsent.NONE.name();
        d.shipReminded = false;
        d.overdueFlag = false;
        d.pickupCheckStatus = PickupCheckStatus.NONE.name();
        d.version = 0;
        d.createdAt = s.ldt(now);
        d.updatedAt = d.createdAt;
        return d;
    }

    void insertItem(String deliveryNo, FulfillmentLineDto l, BigDecimal quantity) {
        DeliveryItemRow i = new DeliveryItemRow();
        i.id = s.ids.nextId();
        i.deliveryNo = deliveryNo;
        i.itemId = l.itemId();
        i.offerId = l.offerId();
        i.productId = l.productId();
        i.itemType = l.itemType() == null ? "GOODS" : l.itemType();
        i.title = l.title() == null ? "" : l.title();
        i.quantity = quantity;
        i.shippedQuantity = BigDecimal.ZERO;
        i.interceptedQuantity = BigDecimal.ZERO;
        i.weightLb = l.weightLb();
        i.hazmatClass = l.hazmatClass();
        BigDecimal pay = l.payAmount() == null ? BigDecimal.ZERO : l.payAmount().amount();
        i.payAmount = l.quantity().value().signum() == 0
                        || quantity.compareTo(l.quantity().value()) == 0
                ? pay
                : pay.multiply(quantity).divide(l.quantity().value(), 2, java.math.RoundingMode.HALF_UP);
        i.currency = SiteContext.currencyCode();
        s.deliveryItems.insert(i);
    }

    /** PER_ORDER：支付 + 冷静期；BATCH_AT_CUTOFF：冷静期后的下一个仓库截单时间（仓库时区）。 */
    static Instant autoLabelAt(FulfillmentSettingRow setting, Instant paidAt, StockApi.WarehouseBrief w) {
        Instant afterCooling =
                paidAt.plus(Duration.ofMinutes(setting.coolingMinutes == null ? 30 : setting.coolingMinutes));
        if (!"BATCH_AT_CUTOFF".equals(setting.labelMode) || w == null || w.cutoffTime() == null) {
            return afterCooling;
        }
        ZoneId zone;
        try {
            zone = ZoneId.of(w.timezone() == null ? SiteContext.businessZone().getId() : w.timezone());
        } catch (DateTimeException e) {
            zone = SiteContext.businessZone();
        }
        ZonedDateTime local = afterCooling.atZone(zone);
        LocalTime cutoff = w.cutoffTime();
        LocalDate day = local.toLocalDate();
        ZonedDateTime candidate = day.atTime(cutoff).atZone(zone);
        if (candidate.isBefore(local)) {
            candidate = day.plusDays(1).atTime(cutoff).atZone(zone);
        }
        return candidate.toInstant();
    }

    private static void validate(FulfillCommand cmd) {
        if (cmd == null
                || cmd.orderNo() == null
                || cmd.parentOrderNo() == null
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.orderNoLinesAndShipToAre"));
        }
        for (FulfillmentLineDto l : cmd.lines()) {
            if (l.quantity() == null || !l.quantity().isPositive()) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.quantityMustBePositive"));
            }
        }
    }

    /** 实物须有收件地址（虚拟子单没有收货地址）。 */
    private static void requireShipTo(FulfillCommand cmd) {
        if (!shipToComplete(cmd.shipTo())) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.orderNoLinesAndShipToAre"));
        }
    }

    /**
     * 收件地址可以建发货单：美国地址须有邮编；中国地址邮编选填（设计 §5.5，cn-#24：买家站地址表单“邮政编码（选填）”），以 6 位区划代码定位，
     * 没有邮编不拦（cn-trial 线上测试：不填邮编的中国订单付款后建不了发货单，既不发货也取消不了）。
     */
    static boolean shipToComplete(PostalAddressDto a) {
        if (a == null) {
            return false;
        }
        if ("CN".equals(a.country())) {
            return a.regionCode() != null && !a.regionCode().isBlank();
        }
        return a.zip() != null;
    }

    FulfillmentView view(FulfillmentOrderRow fo) {
        List<String> nos = s
                .deliveries
                .selectList(new QueryWrapper<DeliveryOrderRow>()
                        .eq("fulfillment_no", fo.fulfillmentNo)
                        .orderByAsc("id"))
                .stream()
                .map(d -> d.deliveryNo)
                .toList();
        return new FulfillmentView(fo.fulfillmentNo, fo.orderNo, fo.periodNo, fo.fulfillmentType, fo.status, nos);
    }

    /** 本发货单涉及的行生成作业指引，存 JSON；无指引为空。 */
    private String workInstructions(
            BizIdentity identity,
            List<AllocationView> allocations,
            Map<Long, FulfillmentLineDto> lineById,
            Map<String, String> orderExtAttrs) {
        List<com.yuanyuan.fulfillment.domain.WorkInstructions.Line> lines = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (AllocationView a : allocations) {
            FulfillmentLineDto l = lineById.get(a.itemId());
            if (l != null && seen.add(l.itemId())) {
                lines.add(new com.yuanyuan.fulfillment.domain.WorkInstructions.Line(l.title(), l.extAttrs()));
            }
        }
        List<String> out =
                com.yuanyuan.fulfillment.domain.WorkInstructions.of(extensions, identity, lines, orderExtAttrs);
        return out.isEmpty() ? null : com.yuanyuan.fulfillment.domain.WorkInstructions.toJson(out);
    }
}
