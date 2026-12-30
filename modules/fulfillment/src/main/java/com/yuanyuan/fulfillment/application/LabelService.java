package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.common.log.BizLogContext;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.DeliveryLabeled;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.LabelFailReason;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.LabelOutcome;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackageInput;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackageLine;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.domain.ClaimStatus;
import com.yuanyuan.fulfillment.domain.GoodsNames;
import com.yuanyuan.fulfillment.domain.LabelFailures;
import com.yuanyuan.fulfillment.domain.PackageVoidStatus;
import com.yuanyuan.fulfillment.domain.ParcelEstimator;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentSettingRow;
import com.yuanyuan.fulfillment.infrastructure.PackageItemRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 正向打单（自动与人工共用，履约“自动打单与自动发货”“批量打单”）。三段式，不把外部调用包在数据库事务里：
 * <ol>
 *   <li>抢占：条件更新（status = PENDING_LABEL + version，无售后 / 风控暂停）并把 auto_label_at 推后 10 分钟作为租约，并发的自动任务与人工打单只有一方成功</li>
 *   <li>事务外：地址校验（不可投递 → ADDRESS_INVALID，军邮 → RESTRICTED；渠道不可用时跳过）→ 估算包裹 → 选服务 → 询价 → 购买（幂等键 deliveryNo#seq）</li>
 *   <li>每个包裹买到面单即在新事务写包裹并发 DeliveryLabeled、ShippingLabelCharged（PURCHASE）；全部包裹完成后条件更新发货单为 LABELED，
 *       若期间发货单已被拦截或改地址（版本变化），作废刚买的面单</li>
 * </ol>
 * 失败：人工打单留在异常队列（auto_label_at 置空）；自动打单可重试原因按 5 / 15 分钟退避最多 3 次，不可重试原因立即转人工队列。
 */
@Component
class LabelService {

    private static final Logger log = LoggerFactory.getLogger(LabelService.class);
    static final Duration LEASE = Duration.ofMinutes(10);

    private final FulfillmentStore s;
    private final LabelPurchaser purchaser;
    private final VoidService voids;
    private final LabelFiles files;
    private final AddressVerifier verifier;
    private final TransactionTemplate tx;
    private final ObjectProvider<MeterRegistry> meters;

    LabelService(
            FulfillmentStore s,
            LabelPurchaser purchaser,
            VoidService voids,
            LabelFiles files,
            AddressVerifier verifier,
            TransactionTemplate tx,
            ObjectProvider<MeterRegistry> meters) {
        this.s = s;
        this.purchaser = purchaser;
        this.voids = voids;
        this.files = files;
        this.verifier = verifier;
        this.tx = tx;
        this.meters = meters;
    }

    /**
     * 打单结果指标 shop_label_attempts_total{outcome, reason, mode, biz}（告警“打单失败率 &gt; 10%”，迭代 4 设计变更 #62）；
     * biz 为发货单的业务身份，空串记 unknown（平台 SPI A7，platform-spi #63）。
     */
    private void count(String outcome, String reason, boolean manual, String bizCode) {
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            registry.counter(
                            "shop_label_attempts",
                            "outcome",
                            outcome,
                            "reason",
                            reason,
                            "mode",
                            manual ? "manual" : "auto",
                            "biz",
                            bizCode == null || bizCode.isBlank() ? "unknown" : bizCode)
                    .increment();
        }
    }

    /**
     * 到期的自动打单（AutoLabelJob）。关闭自动打单的卖家在 SQL 里排除：若只在循环里跳过，这些行按 auto_label_at
     * 升序长期占满 LIMIT，其他卖家的到期单永远轮不到（全面 review 缺陷）。逐条隔离异常，一张坏单不影响整批。
     */
    int autoLabelDue(int limit) {
        List<Long> disabledSellers = s
                .settings
                .selectList(new QueryWrapper<FulfillmentSettingRow>()
                        .select("seller_id")
                        .eq("auto_label_enabled", 0))
                .stream()
                .map(r -> r.sellerId)
                .toList();
        List<DeliveryOrderRow> due = s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                .eq("status", DeliveryStatus.PENDING_LABEL.name())
                .le("auto_label_at", s.nowLdt())
                .eq("delivery_by", DeliveryBy.PLATFORM.name())
                .eq("ship_mode", "CARRIER")
                .isNull("aftersale_hold")
                .eq("risk_hold", 0)
                .isNull("dispute_hold")
                .lt("label_attempts", LabelFailures.MAX_ATTEMPTS)
                .notIn(!disabledSellers.isEmpty(), "seller_id", disabledSellers)
                .orderByAsc("auto_label_at")
                .last("LIMIT %d".formatted(limit)));
        int labeled = 0;
        for (DeliveryOrderRow d : due) {
            JobRound.item();
            try {
                if (label(d.deliveryNo, List.of(), false).success()) {
                    labeled++;
                }
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn("auto label failed: delivery={} error={}", d.deliveryNo, e.toString());
            }
        }
        return labeled;
    }

    LabelOutcome label(String deliveryNo, List<PackageInput> overrides, boolean manual) {
        DeliveryOrderRow d = s.delivery(deliveryNo);
        if (!DeliveryStatus.PENDING_LABEL.name().equals(d.status)) {
            return new LabelOutcome(deliveryNo, DeliveryStatus.LABELED.name().equals(d.status), null, null, null);
        }
        if (SupplierShipMode.isSupplier(d)) {
            // 直发发货单由供应商发货（平台 SPI S6），平台不买面单
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "supplierShipped"));
        }
        if (d.aftersaleHold != null) {
            return new LabelOutcome(deliveryNo, false, null, null, LabelFailReason.AFTERSALE_HOLD);
        }
        if (Boolean.TRUE.equals(d.riskHold)) {
            return new LabelOutcome(deliveryNo, false, null, null, LabelFailReason.RISK_HOLD);
        }
        if (d.disputeHold != null) {
            return new LabelOutcome(deliveryNo, false, null, null, LabelFailReason.DISPUTE_HOLD);
        }
        // 包裹计划（含人工覆盖的数量校验）在抢占前算好：校验失败直接 400，不留下租约
        List<Plan> plans = plans(d, s.items(deliveryNo), overrides);
        int claimed = s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("auto_label_at", s.ldt(s.now().plus(LEASE)))
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("delivery_no", deliveryNo)
                        .eq("version", d.version)
                        .eq("status", DeliveryStatus.PENDING_LABEL.name())
                        .isNull("aftersale_hold")
                        .eq("risk_hold", 0)
                        .isNull("dispute_hold"));
        if (claimed == 0) {
            return new LabelOutcome(deliveryNo, false, null, null, null);
        }
        int version = d.version + 1;
        // 打单期间日志带发货单的业务身份（MDC biz_code，平台 SPI A7，platform-spi #62）
        try (BizLogContext.Scope ignored = BizLogContext.open(d.bizCode)) {
            return labelClaimed(d, version, plans, manual);
        } catch (RuntimeException e) {
            // 抢占后的意外异常（发货地址缺失、解密失败、写包裹失败等）：按渠道异常记一次失败——自动打单计次退避、
            // 人工打单清掉租约回到异常队列；否则租约到期后无限重试且不计次，人工单还会被租约带进自动队列（全面 review 缺陷）
            try {
                fail(d, version, LabelFailReason.PROVIDER_ERROR, null, manual);
            } catch (RuntimeException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    /** 已抢占：地址校验 → 逐个包裹事务外购买、短事务落库 → 条件更新为 LABELED（期间被拦截 / 改地址则作废刚买的面单）。 */
    private LabelOutcome labelClaimed(DeliveryOrderRow d, int version, List<Plan> plans, boolean manual) {
        String deliveryNo = d.deliveryNo;
        FulfillmentStore.Receiver receiver = s.decrypt(d.receiverSnapshot);
        AddressCheck check = verify(receiver.address());
        if (check.failure() != null) {
            return fail(d, version, check.failure(), null, manual);
        }
        if (plans.isEmpty()) {
            return finish(d, version, null, null);
        }
        String lastPackage = null;
        String lastTracking = null;
        List<PackageRow> bought = new ArrayList<>();
        // 幂等键 deliveryNo#seq：上次买到面单但没落库时，重试拿到同一个 seq，渠道按键返回已购面单而不重复扣费
        int seq = s.nextPackageSeq(deliveryNo);
        for (Plan plan : plans) {
            String key = deliveryNo + "#" + seq;
            LabelPurchaser.Outcome o = purchaser.buy(purchaseRequest(d, key, plan, receiver, check));
            if (!o.ok()) {
                return fail(d, version, o.failure(), o.failureDetail(), manual);
            }
            int pkgSeq = seq;
            PackageRow p = tx.execute(t -> savePackage(d, pkgSeq, key, plan, o));
            bought.add(p);
            lastPackage = p.packageNo;
            lastTracking = p.trackingNo;
            seq++;
        }
        LabelOutcome out = finish(d, version, lastPackage, lastTracking);
        count(out.success() ? "success" : "superseded", "NONE", manual, d.bizCode);
        // worker 自动打单的订单记录（在打单的业务身份作用域内，带 MDC biz_code；平台 SPI A7，platform-spi #67）
        log.info(
                "label purchased: delivery={} order={} packages={} superseded={}",
                d.deliveryNo,
                d.orderNo,
                bought.size(),
                !out.success());
        if (!out.success()) {
            // 发货单在打单期间被拦截 / 改地址：作废刚买的面单
            tx.executeWithoutResult(t -> bought.forEach(p -> voids.request(s.pkg(p.packageNo))));
        } else {
            bought.forEach(files::keep);
        }
        return out;
    }

    /** 一个包裹的购买请求：包裹价值按行实付分摊、签名阈值看单行实付、危险品取第一个有分类的行。 */
    private LabelPurchaser.Request purchaseRequest(
            DeliveryOrderRow d, String key, Plan plan, FulfillmentStore.Receiver receiver, AddressCheck check) {
        BigDecimal value = BigDecimal.ZERO;
        BigDecimal maxLine = BigDecimal.ZERO;
        String hazmat = null;
        List<ParcelEstimator.Line> lines = new ArrayList<>();
        for (Map.Entry<DeliveryItemRow, BigDecimal> e : plan.lines().entrySet()) {
            DeliveryItemRow i = e.getKey();
            lines.add(new ParcelEstimator.Line(i.itemId, e.getValue(), i.weightLb));
            value = value.add(i.payAmount.multiply(e.getValue()).divide(i.quantity, 2, RoundingMode.HALF_UP));
            maxLine = maxLine.max(i.payAmount);
            hazmat = hazmat == null ? i.hazmatClass : hazmat;
        }
        return new LabelPurchaser.Request(
                d.sellerId,
                Direction.OUTBOUND.name(),
                d.deliveryNo,
                key,
                s.warehouseAddress(d.sellerId, d.warehouseId),
                FulfillmentStore.channelAddress(receiver.address(), receiver.email(), check.residential()),
                lines,
                hazmat,
                maxLine,
                value,
                plan.packaging(),
                plan.weightOz(),
                d.shipRemark,
                check.poBox(),
                GoodsNames.of(plan.lines().keySet().stream().map(i -> i.title).toList()));
    }

    record AddressCheck(LabelFailReason failure, boolean poBox, Boolean residential) {}

    AddressCheck verify(PostalAddressDto a) {
        try {
            AddressVerifier.Verification v = verifier.verify(new AddressVerifier.AddressInput(
                    a.name(), a.phone(), a.street1(), a.street2(), a.city(), a.state(), a.zip(), a.country()));
            if (v.military()) {
                return new AddressCheck(LabelFailReason.RESTRICTED, v.poBox(), v.residential());
            }
            if (!v.deliverable()) {
                return new AddressCheck(LabelFailReason.ADDRESS_INVALID, v.poBox(), v.residential());
            }
            return new AddressCheck(null, v.poBox(), v.residential());
        } catch (BizException e) {
            // 地址校验渠道不可用：降级跳过，交给面单购买时承运商校验
            return new AddressCheck(null, false, null);
        }
    }

    /** FulfillmentApi.verifyAddress：渠道不可用时 deliverable = true 并提示自行核对。 */
    com.yuanyuan.fulfillment.api.FulfillmentApi.AddressCheckView verifyView(PostalAddressDto a) {
        try {
            AddressVerifier.Verification v = verifier.verify(new AddressVerifier.AddressInput(
                    a.name(), a.phone(), a.street1(), a.street2(), a.city(), a.state(), a.zip(), a.country()));
            AddressVerifier.AddressInput g = v.suggested();
            PostalAddressDto standardized = g == null
                    ? null
                    : new PostalAddressDto(
                            a.name(),
                            a.company(),
                            g.line1(),
                            g.line2(),
                            g.city(),
                            g.region(),
                            g.postalCode(),
                            g.country(),
                            a.phone());
            return new com.yuanyuan.fulfillment.api.FulfillmentApi.AddressCheckView(
                    v.deliverable() && !v.military(),
                    standardized,
                    v.poBox(),
                    v.military(),
                    v.residential(),
                    v.messages());
        } catch (BizException e) {
            return new com.yuanyuan.fulfillment.api.FulfillmentApi.AddressCheckView(
                    true,
                    null,
                    false,
                    false,
                    null,
                    List.of("We couldn't verify this address right now. Please double-check it."));
        }
    }

    /** 包裹计划：人工可按行拆包并指定箱规与称重；否则一个包裹装下所有未打单数量。 */
    record Plan(Map<DeliveryItemRow, BigDecimal> lines, String packaging, BigDecimal weightOz) {}

    /**
     * 把发货单拆成待买面单的包裹方案：每行可装数量 = 未发数量减去已出面单（LABELED）包裹里的数量。有本发货单的分包输入时按输入逐包装
     * （某包没列行时装下全部剩余，超过剩余或数量非正报错），否则剩余的全部装一个包裹；空包裹不出方案。
     */
    List<Plan> plans(DeliveryOrderRow d, List<DeliveryItemRow> items, List<PackageInput> overrides) {
        Map<Long, BigDecimal> open = new HashMap<>();
        for (DeliveryItemRow i : items) {
            open.put(i.itemId, FulfillmentStore.remaining(i));
        }
        List<PackageRow> active = s.packagesOf(d.deliveryNo).stream()
                .filter(p -> PackageStatus.LABELED.name().equals(p.status))
                .toList();
        for (List<PackageItemRow> list :
                s.packageItems(active.stream().map(p -> p.packageNo).toList()).values()) {
            for (PackageItemRow pi : list) {
                open.merge(pi.itemId, pi.quantity.negate(), BigDecimal::add);
            }
        }
        Map<Long, DeliveryItemRow> byId = new LinkedHashMap<>();
        items.forEach(i -> byId.put(i.itemId, i));
        List<Plan> out = new ArrayList<>();
        List<PackageInput> mine = overrides == null
                ? List.of()
                : overrides.stream()
                        .filter(o -> d.deliveryNo.equals(o.deliveryNo()))
                        .toList();
        if (!mine.isEmpty()) {
            for (PackageInput in : mine) {
                Map<DeliveryItemRow, BigDecimal> lines = new LinkedHashMap<>();
                if (in.items() == null || in.items().isEmpty()) {
                    byId.values().stream()
                            .filter(i ->
                                    open.getOrDefault(i.itemId, BigDecimal.ZERO).signum() > 0)
                            .forEach(i -> lines.put(i, open.get(i.itemId)));
                } else {
                    for (PackageLine l : in.items()) {
                        DeliveryItemRow i = byId.get(l.itemId());
                        BigDecimal q = l.quantity().value();
                        if (i == null
                                || q.compareTo(open.getOrDefault(l.itemId(), BigDecimal.ZERO)) > 0
                                || q.signum() <= 0) {
                            throw new BizException(
                                    CommonError.COMMON_INVALID_ARGUMENT,
                                    MessageText.variant(
                                            CommonError.COMMON_INVALID_ARGUMENT,
                                            "fulfillment.packageQuantityExceedsWhatIs"));
                        }
                        lines.put(i, q);
                    }
                }
                lines.forEach((i, q) -> open.merge(i.itemId, q.negate(), BigDecimal::add));
                if (!lines.isEmpty()) {
                    out.add(new Plan(lines, in.packagingCode(), in.weightOz()));
                }
            }
            return out;
        }
        Map<DeliveryItemRow, BigDecimal> lines = new LinkedHashMap<>();
        byId.values().stream()
                .filter(i -> open.getOrDefault(i.itemId, BigDecimal.ZERO).signum() > 0)
                .forEach(i -> lines.put(i, open.get(i.itemId)));
        if (!lines.isEmpty()) {
            out.add(new Plan(lines, null, null));
        }
        return out;
    }

    private PackageRow savePackage(DeliveryOrderRow d, int seq, String key, Plan plan, LabelPurchaser.Outcome o) {
        PackageRow existing = s.packages.selectOne(new QueryWrapper<PackageRow>().eq("idempotency_key", key));
        if (existing != null) {
            return existing;
        }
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
        fill(p, o, now);
        p.destZip = d.receiverZip;
        p.idempotencyKey = key;
        s.packages.insert(p);
        for (Map.Entry<DeliveryItemRow, BigDecimal> e : plan.lines().entrySet()) {
            PackageItemRow pi = new PackageItemRow();
            pi.id = s.ids.nextId();
            pi.packageNo = p.packageNo;
            pi.itemId = e.getKey().itemId;
            pi.quantity = e.getValue();
            s.packageItems.insert(pi);
        }
        s.publish(new DeliveryLabeled(
                DomainEvent.newEventId(),
                d.deliveryNo,
                now,
                d.orderNo,
                d.buyerId,
                d.deliveryNo,
                p.packageNo,
                p.carrierCode,
                p.trackingNo,
                d.bizCode));
        charged(p, d.orderNo, null, d.bizCode);
        return p;
    }

    /** 包裹的面单字段（正向与退货共用）。 */
    void fill(PackageRow p, LabelPurchaser.Outcome o, Instant now) {
        p.carrierCode = o.result().carrierCode();
        p.serviceLevel = o.result().serviceLevel();
        p.trackingNo = o.result().trackingNo();
        p.provider = o.provider();
        p.providerShipmentId = o.result().providerShipmentId();
        p.packagingCode = o.parcel().packagingCode();
        p.weightOz = o.parcel().weightOz();
        p.lengthIn = o.parcel().lengthIn();
        p.widthIn = o.parcel().widthIn();
        p.heightIn = o.parcel().heightIn();
        p.labelUrl = o.result().labelUrl();
        p.labelFormat = o.result().labelFormat();
        p.qrCodeUrl = o.result().qrCodeUrl();
        p.postageCost =
                o.result().postage() == null ? null : o.result().postage().amount();
        p.costAdjustment = BigDecimal.ZERO;
        p.insuredValue = o.insuredValue();
        p.signatureRequired = o.signature();
        p.chargeBuyer = false;
        p.claimStatus = ClaimStatus.NONE.name();
        p.currency = SiteContext.currencyCode();
        p.status = PackageStatus.LABELED.name();
        p.voidStatus = PackageVoidStatus.NONE.name();
        p.voidAttempts = 0;
        p.trackStatus = TrackStatus.PRE_TRANSIT.name();
        p.signatureObtained = false;
        p.deliveryPhoto = false;
        p.trackingEditCount = 0;
        p.staleAlerted = false;
        if (o.quote() != null && o.quote().estDays() != null) {
            LocalDate from = s.today().plusDays(o.quote().estDays());
            p.estDeliveryFrom = from;
            p.estDeliveryTo = from.plusDays(2);
        }
        p.labeledAt = s.ldt(now);
        p.version = 0;
        p.createdAt = s.ldt(now);
        p.updatedAt = p.createdAt;
    }

    void charged(PackageRow p, String orderNo, String aftersaleNo, String bizCode) {
        s.publish(new ShippingLabelCharged(
                DomainEvent.newEventId(),
                p.packageNo,
                s.now(),
                p.packageNo,
                orderNo,
                aftersaleNo,
                p.sellerId,
                p.provider,
                "PURCHASE",
                Money.of(Objects.requireNonNullElse(p.postageCost, BigDecimal.ZERO), SiteContext.currency()),
                Money.zero(SiteContext.currency()),
                bizCode));
    }

    private LabelOutcome finish(DeliveryOrderRow d, int version, String packageNo, String trackingNo) {
        Integer n = tx.execute(t -> s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("status", DeliveryStatus.LABELED.name())
                        .set("label_fail_reason", null)
                        .set("label_fail_detail", null)
                        .set("auto_label_at", null)
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("delivery_no", d.deliveryNo)
                        .eq("version", version)
                        .eq("status", DeliveryStatus.PENDING_LABEL.name())));
        boolean ok = n != null && n == 1;
        return new LabelOutcome(d.deliveryNo, ok, packageNo, trackingNo, null);
    }

    private LabelOutcome fail(DeliveryOrderRow d, int version, LabelFailReason reason, String detail, boolean manual) {
        int attempts = d.labelAttempts + (manual ? 0 : 1);
        Duration backoff = !manual && LabelFailures.retryable(reason) ? LabelFailures.backoff(attempts) : null;
        Instant next = backoff == null ? null : s.now().plus(backoff);
        tx.executeWithoutResult(t -> s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("label_fail_reason", reason.name())
                        .set("label_fail_detail", detail)
                        .set("label_attempts", attempts)
                        .set("auto_label_at", s.ldt(next))
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("delivery_no", d.deliveryNo)
                        .eq("version", version)));
        log.info("label failed: delivery={} reason={} manual={} nextAttempt={}", d.deliveryNo, reason, manual, next);
        count("failed", reason.name(), manual, d.bizCode);
        return new LabelOutcome(d.deliveryNo, false, null, null, reason);
    }
}
