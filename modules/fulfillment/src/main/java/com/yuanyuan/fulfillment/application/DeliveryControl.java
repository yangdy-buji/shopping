package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.fulfillment.InterceptLineOutcome;
import com.yuanyuan.events.fulfillment.InterceptResult;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.fulfillment.api.DelayConsent;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLine;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLineResult;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipAllocation;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UpdateReceiverCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UpdateReceiverResult;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.domain.DelayNoticeStatus;
import com.yuanyuan.fulfillment.domain.PickupCheckStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.InterceptMapper;
import com.yuanyuan.fulfillment.infrastructure.InterceptRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.ReceiverChangeMapper;
import com.yuanyuan.fulfillment.infrastructure.ReceiverChangeRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 发货单控制（售后与交易同步调用，履约不反查售后）：拦截、售后暂停 / 恢复、补发、改地址、风控复核解除、已付关单取消。
 * 作废面单统一经 {@link VoidService}（事务内登记，提交后调用渠道）。
 */
@Component
class DeliveryControl {

    static final Set<String> MODIFIABLE = FulfillmentStore.names(
            DeliveryStatus.PENDING_LABEL,
            DeliveryStatus.LABELED,
            DeliveryStatus.PENDING_SELLER_SHIP,
            DeliveryStatus.PENDING_PROVIDER_PICKUP);

    private final FulfillmentStore s;
    private final VoidService voids;
    private final ShipmentProgress progress;
    private final InterceptMapper intercepts;
    private final ReceiverChangeMapper changes;
    private final AddressVerifier verifier;
    private final FulfillCreator creator;
    private final ConsumedEventGuard guard;
    private final WorkOrders workOrders;

    DeliveryControl(
            FulfillmentStore s,
            VoidService voids,
            ShipmentProgress progress,
            InterceptMapper intercepts,
            ReceiverChangeMapper changes,
            AddressVerifier verifier,
            FulfillCreator creator,
            ConsumedEventGuard guard,
            WorkOrders workOrders) {
        this.s = s;
        this.voids = voids;
        this.progress = progress;
        this.intercepts = intercepts;
        this.changes = changes;
        this.verifier = verifier;
        this.creator = creator;
        this.guard = guard;
        this.workOrders = workOrders;
    }

    // ---------------- 拦截 ----------------

    /**
     * 按行拦截未出库数量（履约“拦截”）：逐张发货单从未发数量（数量 − 已发 − 已拦截）扣减，已出库（含挂交接批次）的数量返回失败（OUTBOUND）；
     * 有面单的发货单作废未出库面单，剩余未拦截行回到待打单（有售后暂停时等恢复后再打）；整张扣完转 INTERCEPTED（已有部分发出的转 SHIPPED）。
     * 结果同步确定并立即发 InterceptResult，随后重算子单（可能补发 OrderShipped）。幂等键 aftersaleNo。
     */
    @Transactional
    InterceptResultView intercept(InterceptCommand cmd) {
        if (cmd == null || cmd.aftersaleNo() == null || cmd.orderNo() == null || cmd.lines() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        InterceptRow prior = intercepts.selectById(cmd.aftersaleNo());
        if (prior != null) {
            return FulfillmentStore.JSON.readValue(prior.result, InterceptResultView.class);
        }
        List<DeliveryOrderRow> ds = s.deliveriesOf(cmd.orderNo()).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .map(d -> s.deliveryForUpdate(d.deliveryNo))
                .toList();
        Map<String, Set<Long>> touched = new LinkedHashMap<>();
        List<InterceptLineResult> results = new ArrayList<>();
        for (InterceptLine line : cmd.lines()) {
            BigDecimal want = line.quantity().value();
            BigDecimal got = BigDecimal.ZERO;
            boolean found = false;
            for (DeliveryOrderRow d : ds) {
                if (want.compareTo(got) <= 0) {
                    break;
                }
                DeliveryItemRow item = s.deliveryItems.selectOne(new QueryWrapper<DeliveryItemRow>()
                        .eq("delivery_no", d.deliveryNo)
                        .eq("item_id", line.itemId()));
                if (item == null) {
                    continue;
                }
                found = true;
                BigDecimal take = FulfillmentStore.remaining(item).min(want.subtract(got));
                if (!FulfillmentStore.INTERCEPTABLE.contains(d.status) || take.signum() <= 0) {
                    continue;
                }
                s.deliveryItems.update(
                        null,
                        new UpdateWrapper<DeliveryItemRow>()
                                .setSql("intercepted_quantity = intercepted_quantity + {0}", take)
                                .eq("id", item.id));
                got = got.add(take);
                touched.computeIfAbsent(d.deliveryNo, k -> new LinkedHashSet<>())
                        .add(line.itemId());
            }
            boolean ok = got.compareTo(want) == 0;
            results.add(new InterceptLineResult(
                    line.itemId(),
                    line.quantity(),
                    new Quantity(got),
                    ok,
                    ok ? null : found ? "OUTBOUND" : "NOT_FOUND"));
        }
        List<String> voided = new ArrayList<>();
        for (String deliveryNo : touched.keySet()) {
            voided.addAll(settleAfterCut(s.delivery(deliveryNo), DeliveryStatus.INTERCEPTED.name()));
        }
        InterceptResultView view = new InterceptResultView(false, results, voided);
        InterceptRow row = new InterceptRow();
        row.aftersaleNo = cmd.aftersaleNo();
        row.orderNo = cmd.orderNo();
        row.result = FulfillmentStore.json(view);
        row.createdAt = s.nowLdt();
        intercepts.insert(row);
        s.publish(new InterceptResult(
                DomainEvent.newEventId(),
                cmd.aftersaleNo(),
                s.now(),
                cmd.orderNo(),
                cmd.aftersaleNo(),
                results.stream()
                        .map(r -> new InterceptLineOutcome(
                                r.itemId(), r.requested(), r.intercepted(), r.success(), r.reason()))
                        .toList()));
        progress.recompute(cmd.orderNo());
        return view;
    }

    /** 扣减后整理发货单：作废未出库面单，按剩余数量决定 INTERCEPTED / CANCELLED / SHIPPED / 回到待打单。返回作废的包裹号。 */
    List<String> settleAfterCut(DeliveryOrderRow d, String terminal) {
        List<String> voided = new ArrayList<>();
        for (PackageRow p : s.packagesOf(d.deliveryNo)) {
            if (PackageStatus.LABELED.name().equals(p.status) && voids.request(p)) {
                voided.add(p.packageNo);
            }
        }
        List<DeliveryItemRow> items = s.items(d.deliveryNo);
        boolean nothingLeft =
                items.stream().allMatch(i -> FulfillmentStore.remaining(i).signum() <= 0);
        boolean anyShipped = items.stream().anyMatch(i -> i.shippedQuantity.signum() > 0);
        UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                .set("updated_at", s.nowLdt())
                .setSql("version = version + 1")
                .eq("delivery_no", d.deliveryNo);
        if (nothingLeft && anyShipped) {
            Instant lastOut = s.packagesOf(d.deliveryNo).stream()
                    .map(p -> FulfillmentStore.instant(p.outboundAt))
                    .filter(Objects::nonNull)
                    .max(Comparator.naturalOrder())
                    .orElse(s.now());
            u.set("status", DeliveryStatus.SHIPPED.name())
                    .set("shipped_at", FulfillmentStore.ldt(lastOut))
                    .set("auto_label_at", null);
        } else if (nothingLeft) {
            u.set("status", terminal).set("intercepted_at", s.nowLdt()).set("auto_label_at", null);
        } else if (!voided.isEmpty() && DeliveryStatus.LABELED.name().equals(d.status)) {
            u.set("status", DeliveryStatus.PENDING_LABEL.name())
                    .set("label_attempts", 0)
                    .set("auto_label_at", relabelAt(d));
        } else {
            return voided;
        }
        s.deliveries.update(null, u);
        return voided;
    }

    java.time.LocalDateTime relabelAt(DeliveryOrderRow d) {
        return d.deliveryBy == DeliveryBy.PLATFORM && Boolean.TRUE.equals(s.setting(d.sellerId).autoLabelEnabled)
                ? s.nowLdt()
                : null;
    }

    // ---------------- 售后暂停 ----------------

    @Transactional
    void hold(String aftersaleNo, String orderNo, List<Long> itemIds) {
        for (DeliveryOrderRow d : s.deliveriesOf(orderNo)) {
            if (!FulfillmentStore.INTERCEPTABLE.contains(d.status) || d.aftersaleHold != null) {
                continue;
            }
            boolean hit = itemIds == null
                    || itemIds.isEmpty()
                    || s.items(d.deliveryNo).stream().anyMatch(i -> itemIds.contains(i.itemId));
            if (hit) {
                s.deliveries.update(
                        null,
                        new UpdateWrapper<DeliveryOrderRow>()
                                .set("aftersale_hold", aftersaleNo)
                                .set("updated_at", s.nowLdt())
                                .setSql("version = version + 1")
                                .eq("delivery_no", d.deliveryNo)
                                .isNull("aftersale_hold"));
            }
        }
    }

    @Transactional
    void release(String aftersaleNo, String orderNo) {
        for (DeliveryOrderRow d : s.deliveriesOf(orderNo)) {
            if (!aftersaleNo.equals(d.aftersaleHold)) {
                continue;
            }
            UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                    .set("aftersale_hold", null)
                    .set("updated_at", s.nowLdt())
                    .setSql("version = version + 1")
                    .eq("delivery_no", d.deliveryNo)
                    .eq("aftersale_hold", aftersaleNo);
            if (DeliveryStatus.PENDING_LABEL.name().equals(d.status)
                    && d.autoLabelAt == null
                    && d.labelFailReason == null) {
                u.set("auto_label_at", relabelAt(d));
            }
            s.deliveries.update(null, u);
        }
    }

    // ---------------- 改地址 ----------------

    @Transactional(readOnly = true)
    boolean modifiable(String orderNo) {
        for (DeliveryOrderRow d : s.deliveriesOf(orderNo)) {
            if (!"NORMAL".equals(d.deliveryType)
                    || DeliveryStatus.INTERCEPTED.name().equals(d.status)
                    || DeliveryStatus.CANCELLED.name().equals(d.status)) {
                continue;
            }
            if (!MODIFIABLE.contains(d.status)) {
                return false;
            }
            boolean outbound = s.packagesOf(d.deliveryNo).stream()
                    .anyMatch(p -> PackageStatus.OUTBOUND.name().equals(p.status) || p.handoverBatchNo != null);
            if (outbound) {
                return false;
            }
        }
        return true;
    }

    /**
     * 交易改地址（变更 iteration-3 #10 的 updateReceiver）：全部未终结发货单以 address_version = expectedVersion 且未出库为条件更新收件信息；
     * 已打单的作废面单并回到待打单（auto_label_at = 现在，按新地址立即重打）；riskHold 加风控暂停。幂等键 changeNo + deliveryNo。
     */
    @Transactional
    UpdateReceiverResult updateReceiver(UpdateReceiverCommand cmd) {
        if (cmd == null || cmd.changeNo() == null || cmd.orderNo() == null || cmd.shipTo() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        // 地址校验是外部调用，放在加锁之前（本方法在交易改地址的事务内被调用）
        boolean undeliverable = undeliverable(cmd.shipTo());
        List<DeliveryOrderRow> ds = s.deliveriesOf(cmd.orderNo()).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .filter(d -> !DeliveryStatus.INTERCEPTED.name().equals(d.status)
                        && !DeliveryStatus.CANCELLED.name().equals(d.status))
                .map(d -> s.deliveryForUpdate(d.deliveryNo))
                .toList();
        boolean replay = !ds.isEmpty()
                && ds.stream()
                        .allMatch(d -> changes.selectCount(new QueryWrapper<ReceiverChangeRow>()
                                        .eq("change_no", cmd.changeNo())
                                        .eq("delivery_no", d.deliveryNo))
                                > 0);
        if (replay) {
            return new UpdateReceiverResult(true, null, List.of());
        }
        for (DeliveryOrderRow d : ds) {
            if (!MODIFIABLE.contains(d.status)
                    || s.packagesOf(d.deliveryNo).stream()
                            .anyMatch(p -> PackageStatus.OUTBOUND.name().equals(p.status))) {
                return new UpdateReceiverResult(false, "OUTBOUND", List.of());
            }
            if (d.addressVersion != cmd.expectedVersion()) {
                return new UpdateReceiverResult(false, "VERSION_MISMATCH", List.of());
            }
        }
        if (undeliverable) {
            return new UpdateReceiverResult(false, "UNDELIVERABLE", List.of());
        }
        List<String> relabeled = new ArrayList<>();
        for (DeliveryOrderRow d : ds) {
            if (applyReceiver(d, cmd)) {
                relabeled.add(d.deliveryNo);
            }
        }
        // 上门服务地址随之更新；邮编变化且已约时段的回到待预约（专题“交易状态机与钱货一致性”§8.3）
        if (!ds.isEmpty()) {
            workOrders.updateAddress(
                    cmd.orderNo(),
                    cmd.shipTo(),
                    s.decrypt(ds.getFirst().receiverSnapshot).email());
        }
        return new UpdateReceiverResult(true, null, relabeled);
    }

    /**
     * 一张发货单换收件人：已打单的作废面单并回到待打单（按新地址立即重打），打单异常的重新进入自动打单；
     * 条件更新（address_version = expectedVersion 且仍可改）影响 0 行即并发冲突。返回是否需要重新打单。
     */
    private boolean applyReceiver(DeliveryOrderRow d, UpdateReceiverCommand cmd) {
        String email = s.decrypt(d.receiverSnapshot).email();
        boolean wasLabeled = DeliveryStatus.LABELED.name().equals(d.status);
        if (wasLabeled) {
            for (PackageRow p : s.packagesOf(d.deliveryNo)) {
                if (PackageStatus.LABELED.name().equals(p.status)) {
                    voids.request(p);
                }
            }
        }
        UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                .set("receiver_snapshot", s.encrypt(cmd.shipTo(), email))
                .set("receiver_zip", cmd.shipTo().zip())
                .set(
                        "receiver_state",
                        cmd.shipTo().state() == null ? "" : cmd.shipTo().state().toUpperCase(Locale.ROOT))
                .set(
                        "receiver_city",
                        cmd.shipTo().city() == null ? "" : cmd.shipTo().city())
                .set("address_version", cmd.newVersion())
                .set("address_changed", 1)
                .set("updated_at", s.nowLdt())
                .setSql("version = version + 1")
                .eq("delivery_no", d.deliveryNo)
                .eq("address_version", cmd.expectedVersion())
                .in("status", MODIFIABLE);
        if (cmd.riskHold()) {
            u.set("risk_hold", 1);
        }
        if (wasLabeled) {
            u.set("status", DeliveryStatus.PENDING_LABEL.name())
                    .set("label_attempts", 0)
                    .set("label_fail_reason", null)
                    .set("auto_label_at", relabelAt(d));
        } else if (DeliveryStatus.PENDING_LABEL.name().equals(d.status) && d.labelFailReason != null) {
            // 打单异常（如地址无效）的发货单按新地址重新进入自动打单
            u.set("label_attempts", 0).set("label_fail_reason", null).set("auto_label_at", relabelAt(d));
        }
        if (s.deliveries.update(null, u) == 0) {
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "shipmentChangedConcurrently"));
        }
        ReceiverChangeRow r = new ReceiverChangeRow();
        r.changeNo = cmd.changeNo();
        r.deliveryNo = d.deliveryNo;
        r.newVersion = cmd.newVersion();
        r.createdAt = s.nowLdt();
        try {
            changes.insert(r);
        } catch (DuplicateKeyException ignored) {
            // 同一 changeNo 重放
        }
        return wasLabeled;
    }

    private boolean undeliverable(PostalAddressDto a) {
        try {
            AddressVerifier.Verification v = verifier.verify(new AddressVerifier.AddressInput(
                    a.name(), a.phone(), a.street1(), a.street2(), a.city(), a.state(), a.zip(), a.country()));
            return !v.deliverable() || v.military();
        } catch (BizException e) {
            return false;
        }
    }

    @Transactional
    void releaseRiskHold(long sellerId, String deliveryNo) {
        DeliveryOrderRow d = s.ownedDelivery(sellerId, deliveryNo);
        if (!Boolean.TRUE.equals(d.riskHold)) {
            return;
        }
        UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                .set("risk_hold", 0)
                .set("updated_at", s.nowLdt())
                .setSql("version = version + 1")
                .eq("delivery_no", deliveryNo);
        if (DeliveryStatus.PENDING_LABEL.name().equals(d.status)
                && d.autoLabelAt == null
                && d.labelFailReason == null) {
            u.set("auto_label_at", relabelAt(d));
        }
        s.deliveries.update(null, u);
    }

    // ---------------- 补发 ----------------

    /** 补发（库存已由售后按 RESHIP_DEDUCT 扣减）：按分配每仓一张 RESHIP 发货单（seq 递增），不经冷静期立即进入自动打单。幂等键 aftersaleNo。 */
    @Transactional
    ReshipView reship(ReshipCommand cmd) {
        if (cmd == null
                || cmd.aftersaleNo() == null
                || cmd.allocations() == null
                || cmd.allocations().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        List<DeliveryOrderRow> existing = s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                .eq("source_biz_no", cmd.aftersaleNo())
                .eq("delivery_type", "RESHIP"));
        if (!existing.isEmpty()) {
            return new ReshipView(
                    cmd.aftersaleNo(), existing.stream().map(d -> d.deliveryNo).toList());
        }
        List<DeliveryOrderRow> originals = s.deliveriesOf(cmd.orderNo()).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .toList();
        if (originals.isEmpty()) {
            throw new BizException(FulfillmentError.FUL_DELIVERY_NOT_FOUND);
        }
        DeliveryOrderRow base = originals.getFirst();
        Map<Long, DeliveryItemRow> originalItems = new LinkedHashMap<>();
        originals.forEach(d -> s.items(d.deliveryNo).forEach(i -> originalItems.putIfAbsent(i.itemId, i)));
        Map<Long, List<ReshipAllocation>> byWarehouse = new LinkedHashMap<>();
        cmd.allocations()
                .forEach(a -> byWarehouse
                        .computeIfAbsent(a.warehouseId(), k -> new ArrayList<>())
                        .add(a));
        FulfillmentStore.Receiver receiver = s.decrypt(base.receiverSnapshot);
        PostalAddressDto shipTo = cmd.shipTo() == null ? receiver.address() : cmd.shipTo();
        Instant now = s.now();
        List<String> nos = new ArrayList<>();
        for (Map.Entry<Long, List<ReshipAllocation>> e : byWarehouse.entrySet()) {
            int seq = s.deliveriesOf(cmd.orderNo()).stream()
                            .filter(d -> "RESHIP".equals(d.deliveryType) && d.warehouseId.equals(e.getKey()))
                            .mapToInt(d -> d.seq)
                            .max()
                            .orElse(0)
                    + 1;
            DeliveryOrderRow d = newReshipDelivery(
                    base, e.getKey(), seq, cmd.aftersaleNo(), shipTo, receiver.email(), cmd.shipTo() != null, now);
            s.deliveries.insert(d);
            for (ReshipAllocation a : e.getValue()) {
                insertReshipItem(d.deliveryNo, originalItems.get(a.itemId()), a);
            }
            nos.add(d.deliveryNo);
        }
        return new ReshipView(cmd.aftersaleNo(), nos);
    }

    /** 补发发货单：沿用原单的履约单、配送方与备注；不经冷静期立即进入自动打单，承诺 3 天内发出。 */
    private DeliveryOrderRow newReshipDelivery(
            DeliveryOrderRow base,
            long warehouseId,
            int seq,
            String aftersaleNo,
            PostalAddressDto shipTo,
            String email,
            boolean addressChanged,
            Instant now) {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.id = s.ids.nextId();
        d.deliveryNo = "DL" + d.id;
        d.fulfillmentNo = base.fulfillmentNo;
        d.orderNo = base.orderNo;
        d.parentOrderNo = base.parentOrderNo;
        d.bizCode = base.bizCode;
        d.sellerId = base.sellerId;
        d.buyerId = base.buyerId;
        d.warehouseId = warehouseId;
        d.shipFromAddressId = s.shipFromId(warehouseId);
        d.shipMode = "CARRIER";
        d.deliveryBy = base.deliveryBy;
        d.deliveryType = "RESHIP";
        d.seq = seq;
        d.sourceBizNo = aftersaleNo;
        d.splitByReallocation = false;
        d.status = base.deliveryBy == DeliveryBy.SELLER
                ? DeliveryStatus.PENDING_SELLER_SHIP.name()
                : DeliveryStatus.PENDING_LABEL.name();
        d.receiverSnapshot = s.encrypt(shipTo, email);
        d.receiverZip = shipTo.zip();
        d.receiverState = shipTo.state() == null ? "" : shipTo.state().toUpperCase(Locale.ROOT);
        d.receiverCity = shipTo.city() == null ? "" : shipTo.city();
        d.addressVersion = base.addressVersion;
        d.addressChanged = addressChanged;
        d.riskHold = false;
        d.autoLabelAt = base.deliveryBy == DeliveryBy.SELLER ? null : relabelAt(base);
        d.labelAttempts = 0;
        d.shipRemark = base.shipRemark;
        d.workInstructions = base.workInstructions;
        d.promisedShipBy = FulfillmentStore.ldt(now.plus(Duration.ofDays(3)));
        d.currentShipBy = d.promisedShipBy;
        d.delayNoticeStatus = DelayNoticeStatus.NONE.name();
        d.delaySeq = 0;
        d.delayConsent = DelayConsent.NONE.name();
        d.shipReminded = false;
        d.overdueFlag = false;
        d.pickupCheckStatus = PickupCheckStatus.NONE.name();
        d.version = 0;
        d.createdAt = FulfillmentStore.ldt(now);
        d.updatedAt = d.createdAt;
        return d;
    }

    /** 补发明细：取原发货单行的商品快照，实付按补发数量比例折算（只用于保价与签名阈值，不涉及退款）。 */
    private void insertReshipItem(String deliveryNo, DeliveryItemRow o, ReshipAllocation a) {
        if (o == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.unknownItem", a.itemId()));
        }
        creator.insertItem(
                deliveryNo,
                new FulfillmentLineDto(
                        o.itemId,
                        o.offerId,
                        o.productId,
                        o.itemType,
                        null,
                        o.title,
                        a.quantity(),
                        com.yuanyuan.common.Money.usd(o.payAmount
                                .multiply(a.quantity().value())
                                .divide(o.quantity, 2, java.math.RoundingMode.HALF_UP)),
                        o.weightLb,
                        o.hazmatClass,
                        null),
                a.quantity().value());
    }

    // ---------------- 已付关单 ----------------

    /** 子单关闭（OrderClosed，wasPaid = true，如全额退款后的关闭）：未出库的数量全部取消、作废面单，重算子单。 */
    @ApplicationModuleListener
    void on(OrderClosed e) {
        if (!e.wasPaid() || !guard.firstTime(e.eventId(), "fulfillment.orderClosed")) {
            return;
        }
        for (DeliveryOrderRow d : s.deliveriesOf(e.bizNo())) {
            if (!FulfillmentStore.INTERCEPTABLE.contains(d.status)) {
                continue;
            }
            DeliveryOrderRow locked = s.deliveryForUpdate(d.deliveryNo);
            for (DeliveryItemRow i : s.items(locked.deliveryNo)) {
                BigDecimal left = FulfillmentStore.remaining(i);
                if (left.signum() > 0) {
                    s.deliveryItems.update(
                            null,
                            new UpdateWrapper<DeliveryItemRow>()
                                    .setSql("intercepted_quantity = intercepted_quantity + {0}", left)
                                    .eq("id", i.id));
                }
            }
            settleAfterCut(locked, DeliveryStatus.CANCELLED.name());
        }
        progress.recompute(e.bizNo());
    }
}
