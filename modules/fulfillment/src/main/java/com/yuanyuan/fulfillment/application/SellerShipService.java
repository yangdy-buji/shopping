package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.BatchShipResult;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.CarrierOptionView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ImportTrackingCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackageLine;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.RegisterShipByCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipPackageInput;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipResult;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipRowError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.UpdateTrackingCommand;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.domain.ClaimStatus;
import com.yuanyuan.fulfillment.domain.PackageVoidStatus;
import com.yuanyuan.fulfillment.domain.PickupCheckStatus;
import com.yuanyuan.fulfillment.infrastructure.CarrierRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageItemRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 手工录运单号发货（履约“商家配送：手工发货”“商家配送的时效与风控”；削减线 1；平台配送人工发货见变更 iteration-5 #1053）：
 * <ul>
 *   <li>shipBySeller：商家配送发货单，以及平台配送里走快递、还没有有效面单的发货单（3PL 人工交接回填、自动打单不可用时兜底）；校验地址版本、售后暂停 / 风控暂停 / 已关闭、承运商与运单号格式（carrier.tracking_regex，OTHER 须填名称与查询链接）、
 *       (carrier, tracking_no) 全局唯一（重复记 TRACKING_REUSED 风险日志并拒绝）、按行数量不超过未发数量；通过后写包裹并按“包裹出库”同一套逻辑推进
 *       （库存 ship、PackageShipped、子单重算），提交后经渠道订阅轨迹。幂等键 deliveryNo + trackingNo</li>
 *   <li>importTracking：CSV（deliveryNo,carrierCode,trackingNo,itemId,quantity），按发货单 + 运单号合并成包裹，逐行返回错误码</li>
 *   <li>updateTrackingNo：揽收前、发货后 24 小时内限改一次</li>
 *   <li>PickupCheckJob：发货后 72 小时无揽收 REMINDED（TrackingNotActivated REMIND），120 小时 SUSPECTED_FAKE</li>
 * </ul>
 */
@Component
class SellerShipService {

    private static final Logger log = LoggerFactory.getLogger(SellerShipService.class);

    private final FulfillmentStore s;
    private final ShipmentProgress progress;
    private final DelayService delays;
    private final ChannelLogisticsApi channel;
    private final TransactionTemplate tx;

    SellerShipService(
            FulfillmentStore s,
            ShipmentProgress progress,
            DelayService delays,
            ChannelLogisticsApi channel,
            TransactionTemplate tx) {
        this.s = s;
        this.progress = progress;
        this.delays = delays;
        this.channel = channel;
        this.tx = tx;
    }

    List<CarrierOptionView> carriers() {
        return s
                .carriers
                .selectList(new QueryWrapper<CarrierRow>()
                        .eq("enabled", 1)
                        .eq("seller_selectable", 1)
                        .and(w -> w.isNull("country").or().eq("country", SiteContext.country()))
                        .orderByAsc("carrier_code"))
                .stream()
                .map(c -> new CarrierOptionView(c.carrierCode, c.name, c.trackingRegex, "OTHER".equals(c.carrierCode)))
                .toList();
    }

    ShipResult ship(ShipCommand cmd) {
        return tx.execute(t -> shipInTx(cmd));
    }

    private ShipResult shipInTx(ShipCommand cmd) {
        if (cmd == null || cmd.packages() == null || cmd.packages().isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.atLeastOnePackageIs"));
        }
        DeliveryOrderRow owned = s.ownedDelivery(cmd.sellerId(), cmd.deliveryNo());
        DeliveryOrderRow d = s.deliveryForUpdate(owned.deliveryNo);
        checkManualAllowed(d);
        List<String> packageNos = new ArrayList<>();
        boolean replay = cmd.packages().stream().allMatch(in -> existing(d.deliveryNo, in) != null);
        if (replay) {
            cmd.packages().forEach(in -> packageNos.add(existing(d.deliveryNo, in).packageNo));
            return result(s.delivery(d.deliveryNo), packageNos);
        }
        checkShippable(d, cmd);
        Map<Long, BigDecimal> open = new HashMap<>();
        s.items(d.deliveryNo).forEach(i -> open.put(i.itemId, FulfillmentStore.remaining(i)));
        List<String[]> subscribe = new ArrayList<>();
        int seq = s.nextPackageSeq(d.deliveryNo);
        for (ShipPackageInput in : cmd.packages()) {
            PackageRow prior = existing(d.deliveryNo, in);
            if (prior != null) {
                packageNos.add(prior.packageNo);
                continue;
            }
            String carrier =
                    validateCarrier(in.carrierCode(), in.trackingNo(), in.carrierNameOther(), in.trackingUrl());
            String tracking = in.trackingNo().trim().toUpperCase(Locale.ROOT);
            Map<Long, BigDecimal> lines = packageLines(in, open);
            PackageRow p = insertManual(d, seq++, carrier, tracking, in.carrierNameOther(), in.trackingUrl(), lines);
            progress.shipPackage(p.packageNo, s.now());
            packageNos.add(p.packageNo);
            if (!"OTHER".equals(carrier)) {
                subscribe.add(new String[] {p.trackingProvider, carrier, tracking});
            }
        }
        s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("shipped_by", cmd.operatorId())
                        // 平台配送：之前的打单失败原因与自动打单时间不再适用
                        .set("label_fail_reason", null)
                        .set("label_fail_detail", null)
                        .set("auto_label_at", null)
                        .eq("delivery_no", d.deliveryNo));
        DeliveryOrderRow after = s.delivery(d.deliveryNo);
        if (cmd.newShipBy() != null && FulfillmentStore.UNSHIPPED.contains(after.status)) {
            delays.register(new RegisterShipByCommand(
                    cmd.sellerId(), d.deliveryNo, cmd.newShipBy(), "seller ship page", cmd.operatorId()));
        }
        afterCommitSubscribe(subscribe, s.trackingPhoneLast4(d.orderNo, d.warehouseId));
        return result(after, packageNos);
    }

    /**
     * 外部发货登记（直发：供应商录入运单号，平台 SPI S6 步骤 5）：按「包裹出库」同一套逻辑推进（写包裹 → shipPackage：库存 ship、PackageShipped、
     * 子单重算），提交后经渠道订阅轨迹（失败由轮询兜底）。与商家手工发货共用写包裹与订阅；不做商家发货的暂停、地址版本与运单号格式校验——
     * 供应商发货是已经发生的事实。幂等键 deliveryNo + trackingNo（已有返回原包裹）。调用方事务内、已持发货单行锁。
     */
    PackageRow recordExternalShipment(
            DeliveryOrderRow d, String carrier, String trackingNo, Map<Long, BigDecimal> lines, Instant at) {
        String tracking = trackingNo.trim().toUpperCase(Locale.ROOT);
        PackageRow prior = s.packages.selectOne(
                new QueryWrapper<PackageRow>().eq("idempotency_key", d.deliveryNo + "#" + tracking));
        if (prior != null) {
            return prior;
        }
        PackageRow p = insertManual(d, s.nextPackageSeq(d.deliveryNo), carrier, tracking, null, null, lines);
        progress.shipPackage(p.packageNo, at);
        if (!"OTHER".equals(carrier)) {
            afterCommitSubscribe(
                    List.<String[]>of(new String[] {p.trackingProvider, carrier, tracking}),
                    s.trackingPhoneLast4(d.orderNo, d.warehouseId));
        }
        return p;
    }

    /** 外部发货改运单号（直发：供应商替换运单号）：改包裹并重新订阅轨迹；不受商家「24 小时内限改一次」的限制。 */
    void replaceExternalTracking(PackageRow p, String carrier, String trackingNo) {
        String tracking = trackingNo.trim().toUpperCase(Locale.ROOT);
        String provider = s.provider();
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("carrier_code", carrier)
                        .set("tracking_no", tracking)
                        .set("tracking_provider", provider)
                        .set("idempotency_key", p.bizNo + "#" + tracking)
                        .setSql("tracking_edit_count = tracking_edit_count + 1")
                        .set("updated_at", s.nowLdt())
                        .eq("package_no", p.packageNo));
        if (!"OTHER".equals(carrier)) {
            afterCommitSubscribe(
                    List.<String[]>of(new String[] {provider, carrier, tracking}),
                    s.trackingPhoneLast4(p.orderNo, p.warehouseId));
        }
    }

    /** 哪些发货单可以手工录运单号：商家配送都可以；平台配送只限走快递的（供应商直发由供应商回报，服务方送装走工单）。 */
    private static void checkManualAllowed(DeliveryOrderRow d) {
        if (d.deliveryBy == DeliveryBy.SELLER) {
            return;
        }
        if (SupplierShipMode.isSupplier(d)) {
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "supplierShipped"));
        }
        if (!"CARRIER".equals(d.shipMode)) {
            throw new BizException(FulfillmentError.FUL_SELLER_SHIP_FORBIDDEN);
        }
    }

    /**
     * 平台配送已有未出库的面单时拒绝：先作废（或扫码出库），否则同一件货会有两个运单号、面单费白付。
     * 正在买面单、还没落库的不用拦：发货会推进发货单版本，打单收尾的条件更新落空，刚买的面单自动作废（LabelService）。
     */
    private void checkNoOpenLabel(DeliveryOrderRow d) {
        if (d.deliveryBy != DeliveryBy.SELLER
                && s.packagesOf(d.deliveryNo).stream()
                        .anyMatch(p -> PackageStatus.LABELED.name().equals(p.status))) {
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "voidLabelFirst"));
        }
    }

    /** 手工发货的前置校验：先运单号格式与全局唯一（设计校验顺序，冒用记风控），再发货单状态、各类暂停与地址版本。 */
    private void checkShippable(DeliveryOrderRow d, ShipCommand cmd) {
        // 先校验运单号格式与全局唯一（设计校验顺序），再校验发货单状态
        for (ShipPackageInput in : cmd.packages()) {
            if (existing(d.deliveryNo, in) == null) {
                String carrier =
                        validateCarrier(in.carrierCode(), in.trackingNo(), in.carrierNameOther(), in.trackingUrl());
                if (reused(carrier, in.trackingNo().trim().toUpperCase(Locale.ROOT), null)) {
                    log.warn("RISK TRACKING_REUSED on seller ship: delivery={} carrier={}", d.deliveryNo, carrier);
                    throw new BizException(FulfillmentError.FUL_TRACKING_NO_REUSED);
                }
            }
        }
        if (DeliveryStatus.INTERCEPTED.name().equals(d.status)
                || DeliveryStatus.CANCELLED.name().equals(d.status)) {
            throw new BizException(FulfillmentError.FUL_ORDER_CLOSED);
        }
        checkNoOpenLabel(d);
        String waiting = (d.deliveryBy == DeliveryBy.SELLER
                        ? DeliveryStatus.PENDING_SELLER_SHIP
                        : DeliveryStatus.PENDING_LABEL)
                .name();
        if (!waiting.equals(d.status)
                && !DeliveryStatus.PARTIALLY_SHIPPED.name().equals(d.status)) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        if (d.aftersaleHold != null) {
            throw new BizException(FulfillmentError.FUL_AFTERSALE_HOLD);
        }
        if (Boolean.TRUE.equals(d.riskHold)) {
            throw new BizException(FulfillmentError.FUL_RISK_HOLD);
        }
        if (d.disputeHold != null) {
            throw new BizException(FulfillmentError.FUL_DISPUTE_HOLD);
        }
        if (d.addressVersion != cmd.addressVersion()) {
            throw new BizException(FulfillmentError.FUL_ADDRESS_CHANGED);
        }
    }

    /** 一个包裹装哪些行：未指定行时装下全部未发数量；指定时逐行不得超过未发数量，并从 open 中扣减。 */
    private static Map<Long, BigDecimal> packageLines(ShipPackageInput in, Map<Long, BigDecimal> open) {
        Map<Long, BigDecimal> lines = new LinkedHashMap<>();
        List<PackageLine> items = in.items() == null || in.items().isEmpty()
                ? open.entrySet().stream()
                        .filter(e -> e.getValue().signum() > 0)
                        .map(e -> new PackageLine(e.getKey(), new Quantity(e.getValue())))
                        .toList()
                : in.items();
        for (PackageLine l : items) {
            BigDecimal q = l.quantity().value();
            if (q.signum() <= 0 || q.compareTo(open.getOrDefault(l.itemId(), BigDecimal.ZERO)) > 0) {
                throw new BizException(
                        FulfillmentError.FUL_SHIP_QUANTITY_INVALID,
                        MessageText.variant(FulfillmentError.FUL_SHIP_QUANTITY_INVALID, "item", l.itemId()),
                        Map.of("itemId", String.valueOf(l.itemId())));
            }
            lines.merge(l.itemId(), q, BigDecimal::add);
            open.merge(l.itemId(), q.negate(), BigDecimal::add);
        }
        if (lines.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.nothingLeftToShip"));
        }
        return lines;
    }

    private ShipResult result(DeliveryOrderRow d, List<String> packageNos) {
        FulfillmentOrderRow fo =
                s.orders.selectOne(new QueryWrapper<FulfillmentOrderRow>().eq("fulfillment_no", d.fulfillmentNo));
        return new ShipResult(
                d.deliveryNo, DeliveryStatus.valueOf(d.status), packageNos, fo != null && fo.shippedEventAt != null);
    }

    private PackageRow existing(String deliveryNo, ShipPackageInput in) {
        if (in.trackingNo() == null) {
            return null;
        }
        return s.packages.selectOne(new QueryWrapper<PackageRow>()
                .eq("idempotency_key", deliveryNo + "#" + in.trackingNo().trim().toUpperCase(Locale.ROOT)));
    }

    /** 买家自寄退货可选的快递公司（cn-#35）：启用、适用本站、不含 OTHER，按 sort_order（第一家为缺省选中，美国站 USPS、中国站顺丰）。 */
    List<com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.CarrierView> buyerCarriers() {
        return s
                .carriers
                .selectList(new QueryWrapper<CarrierRow>()
                        .eq("enabled", 1)
                        .ne("carrier_code", "OTHER")
                        .and(w -> w.isNull("country").or().eq("country", SiteContext.country()))
                        .orderByAsc("sort_order IS NULL", "sort_order", "carrier_code"))
                .stream()
                .map(c -> new com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.CarrierView(
                        c.carrierCode, c.name, c.trackingRegex))
                .toList();
    }

    /** 承运商适用本站（中国站 C3-3c，cn-#35）：country 为空（各站通用）或等于站点国家。 */
    static boolean siteCarrier(CarrierRow c) {
        return c.country == null || c.country.equals(SiteContext.country());
    }

    String validateCarrier(String carrierCode, String trackingNo, String nameOther, String url) {
        String code = carrierCode == null ? "" : carrierCode.trim().toUpperCase(Locale.ROOT);
        CarrierRow c = s.carrier(code);
        if (c == null
                || !Boolean.TRUE.equals(c.enabled)
                || !Boolean.TRUE.equals(c.sellerSelectable)
                || !siteCarrier(c)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.unknownCarrier"));
        }
        if ("OTHER".equals(code)
                && (nameOther == null || nameOther.isBlank() || url == null || !url.startsWith("http"))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.carrierNameAndTrackingLink"));
        }
        String t = trackingNo == null ? "" : trackingNo.trim().toUpperCase(Locale.ROOT);
        if (t.isEmpty() || t.length() > 64 || (c.trackingRegex != null && !Pattern.matches(c.trackingRegex, t))) {
            throw new BizException(FulfillmentError.FUL_TRACKING_NO_INVALID);
        }
        return code;
    }

    private boolean reused(String carrier, String tracking, String exceptPackage) {
        return s.packages.selectCount(new QueryWrapper<PackageRow>()
                        .eq("carrier_code", carrier)
                        .eq("tracking_no", tracking)
                        .ne(exceptPackage != null, "package_no", exceptPackage))
                > 0;
    }

    private PackageRow insertManual(
            DeliveryOrderRow d,
            int seq,
            String carrier,
            String tracking,
            String nameOther,
            String url,
            Map<Long, BigDecimal> lines) {
        Instant now = s.now();
        PackageRow p = new PackageRow();
        p.id = s.ids.nextId();
        p.packageNo = s.nextPackageNo();
        p.direction = Direction.OUTBOUND.name();
        p.bizNo = d.deliveryNo;
        p.orderNo = d.orderNo;
        p.bizCode = s.bizCodeOfDelivery(d);
        p.seq = seq;
        p.sellerId = d.sellerId;
        p.warehouseId = d.warehouseId;
        p.carrierCode = carrier;
        p.trackingNo = tracking;
        p.trackingProvider = s.provider();
        p.carrierNameOther = "OTHER".equals(carrier) ? nameOther : null;
        p.trackingUrl = "OTHER".equals(carrier) ? url : null;
        p.trackingEditCount = 0;
        p.costAdjustment = BigDecimal.ZERO;
        p.signatureRequired = false;
        p.chargeBuyer = false;
        p.claimStatus = ClaimStatus.NONE.name();
        p.currency = SiteContext.currencyCode();
        p.status = PackageStatus.LABELED.name();
        p.voidStatus = PackageVoidStatus.NONE.name();
        p.voidAttempts = 0;
        p.trackStatus = TrackStatus.PRE_TRANSIT.name();
        p.signatureObtained = false;
        p.deliveryPhoto = false;
        p.staleAlerted = true;
        p.destZip = d.receiverZip;
        p.idempotencyKey = d.deliveryNo + "#" + tracking;
        p.version = 0;
        p.createdAt = s.ldt(now);
        p.updatedAt = p.createdAt;
        s.packages.insert(p);
        lines.forEach((itemId, q) -> {
            PackageItemRow pi = new PackageItemRow();
            pi.id = s.ids.nextId();
            pi.packageNo = p.packageNo;
            pi.itemId = itemId;
            pi.quantity = q;
            s.packageItems.insert(pi);
        });
        return p;
    }

    /**
     * @param list 每项是提供方、快递公司、运单号
     * @param phoneLast4 手机号后四位（中国站顺丰查轨迹要，物流契约 1.2，cn-#49），美国站为空
     */
    private void afterCommitSubscribe(List<String[]> list, String phoneLast4) {
        if (list.isEmpty()) {
            return;
        }
        Runnable r = () -> list.forEach(x -> {
            try {
                channel.subscribeTracking(x[0], x[1], x[2], phoneLast4);
            } catch (RuntimeException e) {
                log.warn(
                        "subscribe tracking failed (poll will cover): carrier={} error={}",
                        x[1],
                        e.getClass().getSimpleName());
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }

    /**
     * 商家批量导入运单号（CSV：deliveryNo, carrier, trackingNo, itemId, quantity，首行可为表头）：同一发货单、承运商、单号的行合成一个包裹，
     * 逐组按单个发货的规则发货。格式错误的行与发货失败的组按行返回错误码（FORMAT_INVALID、TRACKING_REUSED、HOLD、ADDRESS_CHANGED，
     * 其余记 CLOSED），不影响其他组。返回成功行数与错误明细。
     */
    BatchShipResult importTracking(ImportTrackingCommand cmd) {
        String csv = cmd.fileRef() == null ? "" : cmd.fileRef();
        record Row(int no, String deliveryNo, String carrier, String tracking, long itemId, BigDecimal qty) {}
        List<ShipRowError> errors = new ArrayList<>();
        Map<String, List<Row>> groups = new LinkedHashMap<>();
        String[] lines = csv.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || (i == 0 && line.toLowerCase(Locale.ROOT).startsWith("deliveryno"))) {
                continue;
            }
            String[] c = line.split(",", -1);
            try {
                Row r = new Row(
                        i + 1,
                        c[0].trim(),
                        c[1].trim(),
                        c[2].trim(),
                        Long.parseLong(c[3].trim()),
                        new BigDecimal(c[4].trim()));
                groups.computeIfAbsent(r.deliveryNo() + "|" + r.carrier() + "|" + r.tracking(), k -> new ArrayList<>())
                        .add(r);
            } catch (RuntimeException e) {
                errors.add(new ShipRowError(i + 1, c.length > 0 ? c[0].trim() : "", "FORMAT_INVALID"));
            }
        }
        int ok = 0;
        for (List<Row> g : groups.values()) {
            Row first = g.getFirst();
            try {
                DeliveryOrderRow d = s.ownedDelivery(cmd.sellerId(), first.deliveryNo());
                ship(new ShipCommand(
                        cmd.sellerId(),
                        d.deliveryNo,
                        d.addressVersion,
                        List.of(new ShipPackageInput(
                                first.carrier(),
                                null,
                                null,
                                first.tracking(),
                                g.stream()
                                        .map(r -> new PackageLine(r.itemId(), new Quantity(r.qty())))
                                        .toList())),
                        null,
                        cmd.operatorId()));
                ok += g.size();
            } catch (BizException e) {
                String code = switch (e.code()) {
                    // 数量超出可发数量属于 CSV 内容错误，归入 FORMAT_INVALID（设计的行错误码只有这几种）
                    case "FUL_TRACKING_NO_INVALID", "COMMON_INVALID_ARGUMENT", "FUL_SHIP_QUANTITY_INVALID" ->
                        "FORMAT_INVALID";
                    case "FUL_TRACKING_NO_REUSED" -> "TRACKING_REUSED";
                    case "FUL_AFTERSALE_HOLD", "FUL_RISK_HOLD" -> "HOLD";
                    case "FUL_ADDRESS_CHANGED" -> "ADDRESS_CHANGED";
                    default -> "CLOSED";
                };
                g.forEach(r -> errors.add(new ShipRowError(r.no(), r.deliveryNo(), code)));
            }
        }
        return new BatchShipResult(ok, errors.size(), errors);
    }

    void updateTrackingNo(UpdateTrackingCommand cmd) {
        tx.executeWithoutResult(t -> {
            PackageRow p = s.pkgForUpdate(cmd.packageNo());
            if (p == null || p.sellerId != cmd.sellerId()) {
                throw new BizException(FulfillmentError.FUL_PACKAGE_NOT_FOUND);
            }
            boolean within24h = p.outboundAt != null
                    && FulfillmentStore.instant(p.outboundAt)
                            .plus(Duration.ofHours(24))
                            .isAfter(s.now());
            if (p.provider != null || p.pickedUpAt != null || p.trackingEditCount > 0 || !within24h) {
                throw new BizException(FulfillmentError.FUL_TRACKING_UPDATE_DENIED);
            }
            String carrier = validateCarrier(cmd.carrierCode(), cmd.trackingNo(), p.carrierNameOther, p.trackingUrl);
            String tracking = cmd.trackingNo().trim().toUpperCase(Locale.ROOT);
            if (reused(carrier, tracking, p.packageNo)) {
                throw new BizException(FulfillmentError.FUL_TRACKING_NO_REUSED);
            }
            String provider = s.provider();
            s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("carrier_code", carrier)
                            .set("tracking_no", tracking)
                            .set("tracking_provider", provider)
                            .setSql("tracking_edit_count = tracking_edit_count + 1")
                            .set("updated_at", s.nowLdt())
                            .eq("package_no", p.packageNo));
            log.info("seller tracking number changed: package={} operator={}", p.packageNo, cmd.operatorId());
            if (!"OTHER".equals(carrier)) {
                afterCommitSubscribe(
                        List.<String[]>of(new String[] {provider, carrier, tracking}),
                        s.trackingPhoneLast4(p.orderNo, p.warehouseId));
            }
        });
    }

    /** PickupCheckJob：商家配送发货后无揽收的提醒与疑似虚假发货。 */
    int checkPickup(int limit) {
        Instant now = s.now();
        int n = 0;
        n += stage(
                now.minus(Duration.ofHours(72)), PickupCheckStatus.NONE, PickupCheckStatus.REMINDED, "REMIND", limit);
        n += stage(
                now.minus(Duration.ofHours(120)),
                PickupCheckStatus.REMINDED,
                PickupCheckStatus.SUSPECTED_FAKE,
                "SUSPECTED_FAKE",
                limit);
        return n;
    }

    private int stage(Instant shippedBefore, PickupCheckStatus from, PickupCheckStatus to, String stage, int limit) {
        List<DeliveryOrderRow> due = s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                .eq("delivery_by", DeliveryBy.SELLER.name())
                .eq("pickup_check_status", from.name())
                .isNull("first_pickup_at")
                .in("status", FulfillmentStore.names(DeliveryStatus.SHIPPED, DeliveryStatus.PARTIALLY_SHIPPED))
                .isNotNull("shipped_at")
                .lt("shipped_at", s.ldt(shippedBefore))
                .last("LIMIT %d".formatted(limit)));
        FulfillmentStore.eachIsolated(
                FulfillmentJobs.PICKUP_CHECK,
                due,
                d -> d.deliveryNo,
                d -> tx.executeWithoutResult(t -> {
                    int u = s.deliveries.update(
                            null,
                            new UpdateWrapper<DeliveryOrderRow>()
                                    .set("pickup_check_status", to.name())
                                    .set("updated_at", s.nowLdt())
                                    .eq("delivery_no", d.deliveryNo)
                                    .eq("pickup_check_status", from.name())
                                    .isNull("first_pickup_at"));
                    if (u == 1) {
                        s.publish(new TrackingNotActivated(
                                DomainEvent.newEventId(),
                                d.deliveryNo,
                                s.now(),
                                d.orderNo,
                                d.buyerId,
                                d.sellerId,
                                d.deliveryNo,
                                stage,
                                FulfillmentStore.instant(d.shippedAt),
                                s.bizCodeOfDelivery(d)));
                    }
                }));
        return due.size();
    }
}
