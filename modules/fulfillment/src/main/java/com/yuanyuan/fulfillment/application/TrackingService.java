package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.events.channel.logistics.ChannelCostAdjustedEvent;
import com.yuanyuan.events.channel.logistics.ChannelTrackingEvent;
import com.yuanyuan.events.channel.logistics.ChannelVoidResultEvent;
import com.yuanyuan.events.fulfillment.LineQuantity;
import com.yuanyuan.events.fulfillment.LogisticsException;
import com.yuanyuan.events.fulfillment.PackageDelivered;
import com.yuanyuan.events.fulfillment.PackageLost;
import com.yuanyuan.events.fulfillment.PackageRecovered;
import com.yuanyuan.events.fulfillment.PackageReturnedToSender;
import com.yuanyuan.events.fulfillment.PackageTrackingRecovered;
import com.yuanyuan.events.fulfillment.ReturnShipmentException;
import com.yuanyuan.events.fulfillment.ReturnShipmentScanned;
import com.yuanyuan.events.fulfillment.ReturnShipmentSigned;
import com.yuanyuan.events.fulfillment.ShipmentPickedUp;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.domain.PickupCheckStatus;
import com.yuanyuan.fulfillment.domain.TrackProgress;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventMapper;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventRow;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 轨迹消费（履约“轨迹驱动”“丢件判定与找回”“退货物流”）：ChannelTrackingEvent 与兜底轮询共用 {@link #apply}。
 * 轨迹点按 (carrier_code, tracking_no, event_time, raw_code) 去重（只处理新插入的点），包裹行锁串行处理；状态只向前推进（{@link TrackProgress}）。
 * <ul>
 *   <li>首条承运商扫描：正向写 picked_up_at，发货单首次揽收发 ShipmentPickedUp；仍是 LABELED 的包裹（ship_trigger 为首次揽收，或漏扫）在此发货；
 *       退货包裹发 ReturnShipmentScanned（首扫即退）</li>
 *   <li>签收：正向发 PackageDelivered，发货单与子单签收检查；退货发 ReturnShipmentSigned（签收邮编与退货仓不一致标 DEST_MISMATCH；
 *       同一运单号被其他售后单冒用的一并以 TRACKING_REUSED 发出）</li>
 *   <li>异常发 LogisticsException，恢复发 PackageTrackingRecovered；退回发件人发 PackageReturnedToSender；判丢件后又有轨迹 → RECOVERED、PackageRecovered</li>
 * </ul>
 */
@Component
class TrackingService {

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);

    private final FulfillmentStore s;
    private final TrackingEventMapper events;
    private final ShipmentProgress progress;
    private final VoidService voids;
    private final ConsumedEventGuard guard;
    private final ChannelLogisticsApi channel;
    private final TransactionTemplate tx;

    TrackingService(
            FulfillmentStore s,
            TrackingEventMapper events,
            ShipmentProgress progress,
            VoidService voids,
            ConsumedEventGuard guard,
            ChannelLogisticsApi channel,
            TransactionTemplate tx) {
        this.s = s;
        this.events = events;
        this.progress = progress;
        this.voids = voids;
        this.guard = guard;
        this.channel = channel;
        this.tx = tx;
    }

    @ApplicationModuleListener
    void on(ChannelTrackingEvent e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.channelTracking")) {
            return;
        }
        apply(
                e.provider(),
                e.carrierCode(),
                e.trackingNo(),
                e.points().stream()
                        .map(pt -> new Point(
                                pt.eventTime(),
                                pt.stdStatus(),
                                pt.rawCode(),
                                pt.description(),
                                pt.location(),
                                pt.zip(),
                                pt.signatureObtained(),
                                pt.deliveryPhotoAvailable()))
                        .toList());
    }

    @ApplicationModuleListener
    void on(ChannelVoidResultEvent e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.channelVoidResult")) {
            return;
        }
        voids.onResult(e.providerShipmentId(), e.voidStatus());
    }

    @ApplicationModuleListener
    void on(ChannelCostAdjustedEvent e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.channelCostAdjusted")) {
            return;
        }
        PackageRow p = s.packages.selectOne(new QueryWrapper<PackageRow>()
                .eq("provider_shipment_id", e.providerShipmentId())
                .last("LIMIT 1"));
        if (p == null || e.adjustment() == null) {
            return;
        }
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .setSql(
                                "cost_adjustment = cost_adjustment + {0}",
                                e.adjustment().amount())
                        .set("updated_at", s.nowLdt())
                        .eq("package_no", p.packageNo));
        boolean ret = !FulfillmentStore.outbound(p);
        s.publish(new ShippingLabelCharged(
                DomainEvent.newEventId(),
                p.packageNo,
                s.now(),
                p.packageNo,
                ret ? null : p.orderNo,
                ret ? p.bizNo : null,
                p.sellerId,
                p.provider,
                "ADJUSTMENT",
                e.adjustment(),
                e.adjustment(),
                s.bizCodeOfPackage(p)));
        log.warn("carrier cost adjustment recorded, review product weight / packaging: package={}", p.packageNo);
    }

    /** 处理一批轨迹点（调用方事务内）；只认本平台登记过的运单。 */
    /** 标准轨迹点（webhook 事件与兜底轮询共用的内部表示；事件类只能由渠道模块构造）。 */
    record Point(
            Instant eventTime,
            String stdStatus,
            String rawCode,
            String description,
            String location,
            String zip,
            boolean signatureObtained,
            boolean deliveryPhotoAvailable) {}

    void apply(String provider, String carrierCode, String trackingNo, List<Point> points) {
        PackageRow found = s.packages.selectOne(
                new QueryWrapper<PackageRow>().eq("carrier_code", carrierCode).eq("tracking_no", trackingNo));
        if (found == null) {
            log.info("tracking for unknown package ignored: carrier={}", carrierCode);
            return;
        }
        PackageRow p = s.pkgForUpdate(found.packageNo);
        List<Point> sorted =
                points.stream().sorted(Comparator.comparing(Point::eventTime)).toList();
        for (Point pt : sorted) {
            if (PackageStatus.VOIDED.name().equals(p.status)
                    && TrackStatus.EXCEPTION.name().equals(pt.stdStatus())) {
                // 我们自己取消的单，承运商回“已取消 / 已作废”（顺丰），不是物流异常；作废后仍被揽收的照常处理
                continue;
            }
            if (!insert(provider, carrierCode, trackingNo, pt)) {
                continue;
            }
            p = step(p, pt);
        }
    }

    private boolean insert(String provider, String carrierCode, String trackingNo, Point pt) {
        TrackingEventRow r = new TrackingEventRow();
        r.id = s.ids.nextId();
        r.carrierCode = carrierCode;
        r.trackingNo = trackingNo;
        r.eventTime = FulfillmentStore.ldt(pt.eventTime());
        r.stdStatus = pt.stdStatus();
        r.rawCode = pt.rawCode() == null ? pt.stdStatus() : pt.rawCode();
        r.description = pt.description();
        r.location = pt.location();
        r.zip = pt.zip();
        r.signatureObtained = pt.signatureObtained();
        r.deliveryPhoto = pt.deliveryPhotoAvailable();
        r.provider = s.providerOf(provider);
        r.createdAt = s.nowLdt();
        try {
            events.insert(r);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /** 一个新轨迹点对包裹的推进结果（写库后据此发事件）。 */
    private record Step(
            TrackStatus current,
            TrackStatus next,
            boolean firstScan,
            boolean advances,
            boolean recovered,
            String riskFlag) {}

    /**
     * 处理一个新轨迹点：先按状态机写包裹（只向前；首扫写揽收时间；判丢件后又有正常轨迹转 RECOVERED；签收地不符标风控），
     * 再按方向发事件。包裹行已由 {@link #apply} 加锁，同一包裹的轨迹串行处理。
     */
    private PackageRow step(PackageRow p, Point pt) {
        Step r = persistStep(p, pt);
        PackageRow after = s.pkg(p.packageNo);
        if (FulfillmentStore.outbound(p)) {
            return onOutbound(p, after, pt, r);
        }
        onReturn(p, pt, r);
        return after;
    }

    private Step persistStep(PackageRow p, Point pt) {
        Instant at = pt.eventTime();
        TrackStatus current = TrackStatus.valueOf(p.trackStatus);
        TrackStatus next = TrackProgress.normalize(TrackStatus.valueOf(pt.stdStatus()), p.pickedUpAt != null);
        // last_track_at 只随轨迹事件时间前进（乱序到达的旧点不回拨），丢件判定依赖它
        LocalDateTime last = p.lastTrackAt == null || FulfillmentStore.ldt(at).isAfter(p.lastTrackAt)
                ? FulfillmentStore.ldt(at)
                : p.lastTrackAt;
        UpdateWrapper<PackageRow> u = new UpdateWrapper<PackageRow>()
                .set("last_track_at", last)
                .set("latest_event", pt.description())
                .set("updated_at", s.nowLdt())
                .setSql("version = version + 1")
                .eq("package_no", p.packageNo);
        boolean firstScan = p.pickedUpAt == null && TrackProgress.scanned(next);
        if (firstScan) {
            u.set("picked_up_at", FulfillmentStore.ldt(at));
        }
        boolean advances = TrackProgress.advances(current, next);
        if (advances) {
            u.set("track_status", next.name());
        }
        if (advances && next == TrackStatus.DELIVERED) {
            u.set("delivered_at", FulfillmentStore.ldt(at))
                    .set("delivered_zip", pt.zip())
                    .set("signature_obtained", pt.signatureObtained())
                    .set("delivery_photo", pt.deliveryPhotoAvailable());
        }
        boolean recovered = PackageStatus.LOST.name().equals(p.status)
                && advances
                && next != TrackStatus.EXCEPTION
                && next != TrackStatus.RETURN_TO_SENDER;
        if (recovered) {
            u.set("status", PackageStatus.RECOVERED.name());
        }
        String riskFlag = null;
        if (advances && next == TrackStatus.DELIVERED) {
            // 签收邮编与应到邮编（正向为收货邮编、退货为退货仓邮编）不一致：标 DEST_MISMATCH（正向转人工由交易 / 客服按包裹查询处理，#41）
            riskFlag = p.riskFlag != null
                    ? p.riskFlag
                    : (p.destZip != null && pt.zip() != null && !zip5(p.destZip).equals(zip5(pt.zip()))
                            ? "DEST_MISMATCH"
                            : null);
            if (riskFlag != null) {
                u.set("risk_flag", riskFlag);
                if (FulfillmentStore.outbound(p)) {
                    log.warn("RISK delivered zip differs from shipping zip: package={}", p.packageNo);
                }
            }
        }
        s.packages.update(null, u);
        return new Step(current, next, firstScan, advances, recovered, riskFlag);
    }

    /** 正向包裹：首扫发货（漏扫或 ship_trigger 为首次揽收）与 ShipmentPickedUp（每个发货单一次）、找回、签收 / 异常 / 退回 / 恢复事件。 */
    private PackageRow onOutbound(PackageRow p, PackageRow after, Point pt, Step r) {
        Instant at = pt.eventTime();
        TrackStatus next = r.next();
        DeliveryOrderRow d = s.delivery(p.bizNo);
        if (r.firstScan()) {
            if (PackageStatus.LABELED.name().equals(after.status)) {
                progress.shipPackage(p.packageNo, at);
                after = s.pkg(p.packageNo);
            }
            int n = s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("first_pickup_at", FulfillmentStore.ldt(at))
                            .set("pickup_check_status", PickupCheckStatus.PICKED_UP.name())
                            .set("updated_at", s.nowLdt())
                            .eq("delivery_no", d.deliveryNo)
                            .isNull("first_pickup_at"));
            if (n == 1) {
                s.publish(new ShipmentPickedUp(
                        DomainEvent.newEventId(),
                        d.deliveryNo,
                        s.now(),
                        d.orderNo,
                        d.deliveryNo,
                        p.packageNo,
                        d.deliveryBy,
                        at,
                        s.bizCodeOfDelivery(d)));
            }
        }
        if (r.recovered()) {
            s.publish(new PackageRecovered(
                    DomainEvent.newEventId(),
                    p.packageNo,
                    s.now(),
                    d.orderNo,
                    d.deliveryNo,
                    p.packageNo,
                    next.name(),
                    at,
                    s.bizCodeOfDelivery(d)));
        }
        if (r.advances()) {
            publishOutboundTransition(p, d, pt, r);
        }
        return after;
    }

    /** 正向包裹状态前进后的事件：签收（并检查发货单 / 子单是否全部签收）、异常、退回发件人；从异常恢复另发 PackageTrackingRecovered。 */
    private void publishOutboundTransition(PackageRow p, DeliveryOrderRow d, Point pt, Step r) {
        Instant at = pt.eventTime();
        TrackStatus next = r.next();
        switch (next) {
            case DELIVERED -> {
                s.publish(new PackageDelivered(
                        DomainEvent.newEventId(),
                        p.packageNo,
                        s.now(),
                        d.orderNo,
                        d.buyerId,
                        d.deliveryNo,
                        p.packageNo,
                        s.packageItems(p.packageNo).stream().map(i -> i.itemId).toList(),
                        at,
                        d.bizCode));
                progress.deliveryDeliveredCheck(d.deliveryNo, at);
            }
            case EXCEPTION ->
                s.publish(new LogisticsException(
                        DomainEvent.newEventId(),
                        p.packageNo,
                        s.now(),
                        d.orderNo,
                        d.buyerId,
                        d.deliveryNo,
                        p.packageNo,
                        pt.rawCode(),
                        pt.description(),
                        s.bizCodeOfDelivery(d)));
            case RETURN_TO_SENDER -> {
                s.publish(new PackageReturnedToSender(
                        DomainEvent.newEventId(),
                        p.packageNo,
                        s.now(),
                        d.orderNo,
                        d.buyerId,
                        d.deliveryNo,
                        p.packageNo,
                        s.bizCodeOfDelivery(d)));
                progress.registerReturnToSupplier(p, d);
            }
            default -> {}
        }
        if (r.current() == TrackStatus.EXCEPTION && next != TrackStatus.EXCEPTION) {
            s.publish(new PackageTrackingRecovered(
                    DomainEvent.newEventId(), p.packageNo, s.now(), d.orderNo, p.packageNo, s.bizCodeOfDelivery(d)));
        }
    }

    /**
     * 退货包裹：首扫即退（ReturnShipmentScanned）、签收（ReturnShipmentSigned，含冒用同一运单号的售后单）、
     * 异常与退回发件人（ReturnShipmentException，变更 iteration-5 #713）。
     */
    private void onReturn(PackageRow p, Point pt, Step r) {
        Instant at = pt.eventTime();
        if (r.firstScan()) {
            s.publish(new ReturnShipmentScanned(
                    DomainEvent.newEventId(),
                    p.bizNo,
                    s.now(),
                    p.bizNo,
                    p.carrierCode,
                    p.trackingNo,
                    at,
                    s.bizCodeOfPackage(p)));
        }
        if (r.advances() && r.next() == TrackStatus.DELIVERED) {
            s.publish(new ReturnShipmentSigned(
                    DomainEvent.newEventId(),
                    p.bizNo,
                    s.now(),
                    p.bizNo,
                    p.packageNo,
                    at,
                    zip5(pt.zip()),
                    r.riskFlag(),
                    s.bizCodeOfPackage(p)));
            signReusedClaims(p, at, pt.zip());
        }
        // 退货包裹异常 / 退回发件人（变更 iteration-5 #713）：售后据此记录并按是否已退款转客服；只在状态前进到异常时发一次
        if (r.advances() && (r.next() == TrackStatus.EXCEPTION || r.next() == TrackStatus.RETURN_TO_SENDER)) {
            s.publish(new ReturnShipmentException(
                    DomainEvent.newEventId(),
                    p.bizNo,
                    s.now(),
                    p.bizNo,
                    p.packageNo,
                    r.next().name(),
                    pt.rawCode(),
                    at,
                    s.bizCodeOfPackage(p)));
        }
    }

    /** 买家自寄填写了已被使用的运单号：该运单签收时，冒用方以 TRACKING_REUSED 风控标记发出签收（售后转人工）。 */
    private void signReusedClaims(PackageRow owner, Instant at, String zip) {
        for (PackageRow claim : s.packages.selectList(new QueryWrapper<PackageRow>()
                .eq("claimed_tracking_no", owner.trackingNo)
                .eq("direction", Direction.RETURN.name())
                .isNull("delivered_at"))) {
            s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("delivered_at", FulfillmentStore.ldt(at))
                            .set("track_status", TrackStatus.DELIVERED.name())
                            .eq("package_no", claim.packageNo));
            s.publish(new ReturnShipmentSigned(
                    DomainEvent.newEventId(),
                    claim.bizNo,
                    s.now(),
                    claim.bizNo,
                    claim.packageNo,
                    at,
                    zip5(zip),
                    "TRACKING_REUSED",
                    s.bizCodeOfPackage(claim)));
        }
    }

    static String zip5(String zip) {
        if (zip == null) {
            return null;
        }
        String z = zip.trim();
        return z.length() > 5 ? z.substring(0, 5) : z;
    }

    // ---------------- 兜底轮询与丢件判定 ----------------

    /**
     * 每 6 小时：未终结且 24 小时无新轨迹的包裹主动查询（EasyPost 重试 6 次后放弃，必须保留兜底）。
     *
     * <p>“无新轨迹”看 last_track_at（只随轨迹事件时间推进）；轮询本身只推进 last_polled_at 游标（V202612218301）。
     * 不能把轮询时间写进 last_track_at：否则安静包裹每天被刷新一次，丢件判定“最近 N 天无新轨迹”永远不成立。
     * 按游标升序取批次，查询失败的包裹也推进游标，避免一批坏运单长期占满 LIMIT。外部查询不在事务内，结果用短事务写回。
     */
    int poll(int limit) {
        LocalDateTime staleBefore = s.ldt(s.now().minus(Duration.ofHours(24)));
        List<PackageRow> stale = s.packages.selectList(new QueryWrapper<PackageRow>()
                .in(
                        "status",
                        FulfillmentStore.names(
                                PackageStatus.OUTBOUND,
                                PackageStatus.LOST,
                                PackageStatus.RECOVERED,
                                PackageStatus.LABELED,
                                PackageStatus.MANUAL))
                .isNotNull("tracking_no")
                .in("track_status", FulfillmentStore.OPEN_TRACK)
                .and(w -> w.and(x -> x.isNull("last_track_at").lt("created_at", staleBefore))
                        .or()
                        .lt("last_track_at", staleBefore))
                .and(w -> w.eq("direction", Direction.RETURN.name()).or().ne("status", PackageStatus.LABELED.name()))
                .orderByAsc("last_polled_at")
                .orderByAsc("id")
                .last("LIMIT %d".formatted(limit)));
        int n = 0;
        for (PackageRow p : stale) {
            JobRound.item();
            try {
                List<Point> pts = channel
                        .queryTracking(
                                s.trackingProviderOf(p),
                                p.carrierCode,
                                p.trackingNo,
                                s.trackingPhoneLast4(p.orderNo, p.warehouseId))
                        .stream()
                        .map(TrackingService::point)
                        .toList();
                tx.executeWithoutResult(t -> {
                    apply(s.trackingProviderOf(p), p.carrierCode, p.trackingNo, pts);
                    markPolled(p.packageNo);
                });
                n++;
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn(
                        "tracking poll failed: package={} error={}",
                        p.packageNo,
                        e.getClass().getSimpleName());
                tx.executeWithoutResult(t -> markPolled(p.packageNo));
            }
        }
        return n;
    }

    private static Point point(ChannelLogisticsApi.TrackingEvent e) {
        return new Point(
                e.eventTime(),
                e.stdStatus().name(),
                e.rawCode(),
                e.description(),
                e.location(),
                e.zip(),
                e.signatureObtained(),
                e.deliveryPhotoAvailable());
    }

    private void markPolled(String packageNo) {
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("last_polled_at", s.nowLdt())
                        .eq("package_no", packageNo));
    }

    /**
     * 丢件判定（每小时）：已出库包裹超过承诺送达上限 + N 天（无承诺送达按出库 + 最长时效 7 天）且最近 N 天无新轨迹（N 默认 5，sys_config fulfillment.lost-days）
     * → LOST、发 PackageLost；理赔截止按 claim_window_days（默认 60 天，待核实）。
     */
    int markLost(int limit) {
        int days = s.config.getInt("fulfillment.lost-days", 5);
        int claimWindow = s.config.getInt("fulfillment.claim-window-days", 60);
        Instant now = s.now();
        LocalDateTime quietSince = s.ldt(now.minus(Duration.ofDays(days)));
        // 按 id 游标分页扫完全部候选：承诺送达还没到期的包裹会被跳过，若只取一页，它们会长期占满 LIMIT，
        // 真正超期的包裹永远判不到（全面 review 缺陷）。每页批量读发货单，避免逐包裹查询。
        AtomicInteger lost = new AtomicInteger();
        long cursor = 0;
        while (true) {
            List<PackageRow> page = s.packages.selectList(new QueryWrapper<PackageRow>()
                    .eq("status", PackageStatus.OUTBOUND.name())
                    .eq("direction", Direction.OUTBOUND.name())
                    .in("track_status", FulfillmentStore.OPEN_TRACK)
                    .lt("outbound_at", quietSince)
                    .and(w -> w.isNull("last_track_at").or().lt("last_track_at", quietSince))
                    .gt("id", cursor)
                    .orderByAsc("id")
                    .last("LIMIT %d".formatted(limit)));
            if (page.isEmpty()) {
                return lost.get();
            }
            Map<String, DeliveryOrderRow> deliveries =
                    s.deliveriesByNo(page.stream().map(p -> p.bizNo).distinct().toList());
            List<PackageRow> due = page.stream()
                    .filter(p -> lostDue(p, deliveries.get(p.bizNo), now, days))
                    .toList();
            FulfillmentStore.eachIsolated(FulfillmentJobs.PACKAGE_LOST, due, p -> p.packageNo, p -> {
                if (markLost(p, deliveries.get(p.bizNo), now, claimWindow)) {
                    lost.incrementAndGet();
                }
            });
            if (page.size() < limit) {
                return lost.get();
            }
            cursor = page.getLast().id;
        }
    }

    /** 超过承诺送达上限（没有承诺按出库 + 最长时效 7 天）+ N 天；发货单缺失的包裹跳过并告警。 */
    private static boolean lostDue(PackageRow p, DeliveryOrderRow d, Instant now, int days) {
        if (d == null) {
            log.warn("package-lost skipped a package without delivery: package={}", p.packageNo);
            return false;
        }
        Instant base = d.promisedDeliveryLatest != null
                ? FulfillmentStore.instant(d.promisedDeliveryLatest)
                : FulfillmentStore.instant(p.outboundAt).plus(Duration.ofDays(7));
        return !now.isBefore(base.plus(Duration.ofDays(days)));
    }

    /** 条件更新 OUTBOUND → LOST（并发的轨迹推进先到则放弃，返回 false）并发 PackageLost。 */
    private boolean markLost(PackageRow p, DeliveryOrderRow d, Instant now, int claimWindow) {
        Boolean done = tx.execute(t -> {
            int u = s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("status", PackageStatus.LOST.name())
                            .set("lost_at", s.nowLdt())
                            .set("claim_deadline_at", s.ldt(now.plus(Duration.ofDays(claimWindow))))
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("package_no", p.packageNo)
                            .eq("status", PackageStatus.OUTBOUND.name()));
            if (u == 0) {
                return false;
            }
            s.publish(new PackageLost(
                    DomainEvent.newEventId(),
                    p.packageNo,
                    now,
                    d.orderNo,
                    d.buyerId,
                    d.deliveryNo,
                    p.packageNo,
                    s.packageItems(p.packageNo).stream()
                            .map(i -> new LineQuantity(i.itemId, new Quantity(i.quantity)))
                            .toList(),
                    FulfillmentStore.instant(p.lastTrackAt == null ? p.outboundAt : p.lastTrackAt),
                    s.bizCodeOfDelivery(d)));
            return true;
        });
        return Boolean.TRUE.equals(done);
    }

    /** 已打单超过 48 小时仍未出库：告警仓库漏发或面单丢失（每个包裹只告警一次）。 */
    int alertLabeledNotShipped(int limit) {
        List<PackageRow> stale = s.packages.selectList(new QueryWrapper<PackageRow>()
                .eq("status", PackageStatus.LABELED.name())
                .eq("direction", Direction.OUTBOUND.name())
                .eq("stale_alerted", 0)
                .lt("labeled_at", s.ldt(s.now().minus(Duration.ofHours(48))))
                .last("LIMIT %d".formatted(limit)));
        for (PackageRow p : stale) {
            log.warn("ALERT labeled but not shipped for 48h: package={} delivery={}", p.packageNo, p.bizNo);
            s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>().set("stale_alerted", 1).eq("package_no", p.packageNo));
        }
        return stale.size();
    }
}
