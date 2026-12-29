package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SignedTokens;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.PickupExpiring;
import com.yuanyuan.events.fulfillment.PickupOverdue;
import com.yuanyuan.events.fulfillment.PickupReady;
import com.yuanyuan.events.fulfillment.PickupRefundRequired;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PickupDeskApi;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderRow;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 门店自提单（变更 cn-#144，设计 24 页 §5.4、§5.5）。所有写操作先锁发货单再判状态，与买家取消（{@link DeliveryIntercepts}）用同一把锁，三方只有一个成功。
 *
 * <p>退款不在这里做：无法备货与到期只标记 refund_requested_at 并发 PickupRefundRequired，售后走现有的拦截、回库、退款；标记后不能再备好或交货。
 * 门店停用、关闭自提或关掉总开关不影响已下的单，所以门店一律按编号读取。
 */
@Component
class PickupDesk implements PickupDeskApi {

    private static final Logger log = LoggerFactory.getLogger(PickupDesk.class);

    static final String SHIP_MODE = "PICKUP";
    static final String STAFF_CODE = "STAFF_CODE";
    static final String SELF_SCAN = "SELF_SCAN";
    static final String STAFF_RECORDED = "STAFF_RECORDED";
    /** 逾期未取结案：货没有交给买家（{@link #closeUncollected}）。 */
    static final String UNCOLLECTED = "UNCOLLECTED";

    static final String EXPIRED = "EXPIRED";
    static final String UNAVAILABLE = "UNAVAILABLE";
    /** 买家出示的动态取货码（{@link SignedTokens}）的用途。 */
    static final String CODE_PURPOSE = "pickup-code";

    private static final String CODE_HMAC = "pickup-code";
    private static final String PHONE_HMAC = "pickup-phone";
    static final String DUE_MAX = "fulfillment.pickup.due-max-amount";
    static final String HOLD_DAYS = "fulfillment.pickup.hold-days";
    static final String REMIND_HOURS = "fulfillment.pickup.remind-before-hours";
    static final String EXTEND_MAX = "fulfillment.pickup.extend-max-days";
    private static final int MAX_PACKAGES = 20;
    private static final int NOTE_MAX = 255;
    /** 取货号字母，去掉易混的 I 与 O；每个字母 999 号，用完从头循环。 */
    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ";

    private static final int SEQ_CYCLE = LETTERS.length() * 999;
    static final Set<String> OPEN =
            FulfillmentStore.names(DeliveryStatus.PENDING_PICKUP_PREP, DeliveryStatus.READY_FOR_PICKUP);
    private static final String WITH_STATUS = "SELECT delivery_no FROM delivery_order WHERE ship_mode = 'PICKUP' AND ";
    /** 待取货且没有售后、争议在处理：只有这些计保留期。 */
    private static final String COUNTING =
            WITH_STATUS + "status = 'READY_FOR_PICKUP' AND aftersale_hold IS NULL AND dispute_hold IS NULL";

    private final FulfillmentStore s;
    private final VirtualStore keys;
    private final PickupOrderMapper pickups;
    private final ShipmentProgress progress;
    private final MerchantApi merchants;
    private final DeliveryIntercepts intercepts;
    private final TransactionTemplate tx;

    PickupDesk(
            FulfillmentStore s,
            VirtualStore keys,
            PickupOrderMapper pickups,
            ShipmentProgress progress,
            MerchantApi merchants,
            DeliveryIntercepts intercepts,
            PlatformTransactionManager txm) {
        this.s = s;
        this.keys = keys;
        this.pickups = pickups;
        this.progress = progress;
        this.merchants = merchants;
        this.intercepts = intercepts;
        this.tx = new TransactionTemplate(txm);
    }

    // ================================================================ 建单

    /** 随发货单一起建自提单（{@link FulfillCreator}）。 */
    void create(FulfillCommand cmd, DeliveryOrderRow d, Instant paidAt, Instant now) {
        StoreView store = store(cmd.pickup().storeId());
        PickupOrderRow po = new PickupOrderRow();
        po.id = s.ids.nextId();
        po.deliveryNo = d.deliveryNo;
        po.orderNo = d.orderNo;
        po.sellerId = d.sellerId;
        po.buyerId = d.buyerId;
        po.storeId = cmd.pickup().storeId();
        po.storeName = cmd.pickup().storeName() == null ? "" : cmd.pickup().storeName();
        po.payAmount = cmd.lines().stream()
                .map(l ->
                        l.payAmount() == null ? BigDecimal.ZERO : l.payAmount().amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        po.currency = SiteContext.currencyCode();
        String last4 = last4(cmd.shipTo().phone());
        po.phoneLast4Hash = last4 == null ? null : keys.hmac(PHONE_HMAC, last4);
        if (store != null) {
            ZoneId zone = ZoneId.of(store.timezone());
            Instant ready =
                    store.pickup().readyAt(paidAt, s.config.getInt(PickupStores.DEFAULT_PREP_MINUTES, 120), zone);
            po.expectedReadyAt = FulfillmentStore.ldt(ready);
            po.cancelUntil = FulfillmentStore.ldt(store.pickup().cancelUntil(ready, zone));
        }
        po.packageCount = 1;
        po.selfService = false;
        po.extendedDays = 0;
        po.createdAt = FulfillmentStore.ldt(now);
        po.updatedAt = po.createdAt;
        pickups.insert(po);
    }

    // ================================================================ 备货

    @Override
    @Transactional
    public PickupLabel markReady(DeskCommand cmd, int packageCount, Money due) {
        if (packageCount < 1 || packageCount > MAX_PACKAGES) {
            throw invalid("fulfillment.pickupPackageCount", MAX_PACKAGES);
        }
        BigDecimal max = new BigDecimal(s.config.getString(DUE_MAX, "50"));
        if (due != null && (due.amount().signum() <= 0 || due.amount().compareTo(max) > 0)) {
            throw invalid("fulfillment.pickupDue", max.toPlainString());
        }
        Locked l = lock(cmd);
        requireStatus(l, DeliveryStatus.PENDING_PICKUP_PREP, "notPreparing");
        requireNoHold(l);
        Instant now = s.now();
        PickupOrderRow po = l.po;
        StoreView store = store(po.storeId);
        String code = newCode();
        String token = Hashes.randomToken();
        po.packageCount = packageCount;
        po.dueAmount = due == null ? null : due.amount();
        po.codeHash = keys.hmac(CODE_HMAC, code);
        po.codeCipher = keys.encrypt(code);
        po.labelTokenHash = Hashes.sha256Hex(token);
        po.selfService = store != null && store.pickup().selfServiceEnabled();
        po.readyAt = FulfillmentStore.ldt(now);
        po.readyBy = cmd.operatorId();
        startHold(po, store, now);
        assignNo(po);
        status(l.d, DeliveryStatus.READY_FOR_PICKUP);
        publishReady(l.d, po, false);
        return label(po, token);
    }

    /** 占用下一个取货号并保存；两名店员同时点“已备好”撞号时由唯一键拦下，重取。 */
    private void assignNo(PickupOrderRow po) {
        for (int i = 0; ; i++) {
            PickupOrderRow last = pickups.selectOne(new QueryWrapper<PickupOrderRow>()
                    .select("pickup_seq")
                    .eq("store_id", po.storeId)
                    .isNotNull("pickup_seq")
                    .orderByDesc("ready_at", "id")
                    .last("LIMIT 1"));
            po.pickupSeq = ((last == null ? -1 : last.pickupSeq) + 1 + i) % SEQ_CYCLE;
            po.activeSeq = po.pickupSeq;
            try {
                save(po);
                return;
            } catch (DuplicateKeyException e) {
                if (i >= 20) {
                    throw e;
                }
            }
        }
    }

    @Override
    @Transactional
    public PickupLabel reissueLabel(DeskCommand cmd) {
        Locked l = lock(cmd);
        requireStatus(l, DeliveryStatus.READY_FOR_PICKUP, "notReady");
        String token = Hashes.randomToken();
        l.po.labelTokenHash = Hashes.sha256Hex(token);
        save(l.po);
        return label(l.po, token);
    }

    @Override
    @Transactional
    public void cannotPrepare(DeskCommand cmd, List<Long> unsellableItemIds, String reason) {
        String note = requireNote(reason);
        Locked l = lock(cmd);
        if (!OPEN.contains(l.d.status)) {
            throw notAllowed("closed");
        }
        requireNoHold(l);
        Set<Long> mine = s.items(l.d.deliveryNo).stream().map(i -> i.itemId).collect(Collectors.toSet());
        List<Long> bad = unsellableItemIds == null ? List.of() : unsellableItemIds;
        if (!mine.containsAll(bad)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        requestRefund(l, UNAVAILABLE, note, bad);
    }

    // ================================================================ 交货

    @Override
    @Transactional(readOnly = true)
    public PickupRow lookup(PickupLookup q) {
        PickupOrderRow po = resolve(q);
        if (po == null || po.sellerId != q.sellerId()) {
            throw new BizException(FulfillmentError.FUL_PICKUP_CODE_INVALID);
        }
        DeliveryOrderRow d = s.delivery(po.deliveryNo);
        StoreView store = store(po.storeId);
        return row(po, d, s.items(d.deliveryNo), store, block(po, d, store, q.storeId()));
    }

    private PickupOrderRow resolve(PickupLookup q) {
        if (q.token() != null && !q.token().isBlank()) {
            Optional<String> no =
                    SignedTokens.verify(keys.hmacKey(), CODE_PURPOSE, q.token().trim(), s.now());
            return no.map(this::find).orElse(null);
        }
        String code = q.code() == null ? "" : q.code().replaceAll("\\s", "");
        if (!code.matches("\\d{8}")) {
            return null;
        }
        PickupOrderRow po = pickups.selectOne(new QueryWrapper<PickupOrderRow>()
                .eq("code_hash", keys.hmac(CODE_HMAC, code))
                .orderByDesc("id")
                .last("LIMIT 1"));
        if (po == null || po.phoneLast4Hash == null) {
            return po;
        }
        String last4 = last4(q.phoneLast4());
        return last4 != null && Hashes.constantTimeEquals(po.phoneLast4Hash, keys.hmac(PHONE_HMAC, last4)) ? po : null;
    }

    @Override
    @Transactional
    public void handOver(HandOver cmd) {
        if (!STAFF_CODE.equals(cmd.method()) && !SELF_SCAN.equals(cmd.method())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Locked l = lock(new DeskCommand(cmd.sellerId(), cmd.deliveryNo(), cmd.operatorId()));
        if (l.po.handedOverAt != null) {
            requireCollected(l);
            return; // 重复点击只记一次
        }
        requireStatus(l, DeliveryStatus.READY_FOR_PICKUP, "notReady");
        requireNoHold(l);
        if (l.po.storeId != cmd.storeId()) {
            throw notAllowed("wrongStore", l.po.storeName);
        }
        if (l.po.dueAmount != null && !cmd.dueCollected()) {
            throw notAllowed("due", l.po.dueAmount.toPlainString());
        }
        // 过了最晚取货时间仍可由店员交货：到期不退款，店员催领（用户 2026-12-28 决定）
        deliver(l, cmd.method(), cmd.operatorId(), trim(cmd.note()));
    }

    @Override
    @Transactional
    public void recordHandedOver(DeskCommand cmd, String reason) {
        String note = requireNote(reason);
        Locked l = lock(cmd);
        requireStatus(l, DeliveryStatus.READY_FOR_PICKUP, "notReady");
        String cancelNo = l.po.cancelAftersaleNo;
        if (cancelNo != null) {
            requireNoDisputeOrRisk(l); // 在等确认的取消本身不挡：查实已取走，这次取消不退款
            clearCancel(l.po);
        } else {
            requireNoHold(l);
        }
        deliver(l, STAFF_RECORDED, cmd.operatorId(), note);
        if (cancelNo != null) {
            intercepts.resolveShelfCheck(cancelNo, false);
        }
    }

    @Override
    @Transactional
    public void closeUncollected(DeskCommand cmd, String reason) {
        String note = requireNote(reason);
        Locked l = lock(cmd);
        requireStatus(l, DeliveryStatus.READY_FOR_PICKUP, "notReady");
        requireNoHold(l);
        if (!expired(l.po, store(l.po.storeId), s.now())) {
            throw notAllowed("notOverdue");
        }
        // 货由门店处理、不回可售库存：按出库扣减，与交货同一条路，只是方式不同
        deliver(l, UNCOLLECTED, cmd.operatorId(), note);
    }

    /** 现在能不能交给买家（取货码只在能交货时给）。 */
    void requireCollectable(PickupOrderRow po) {
        requireCollectable(new Locked(s.delivery(po.deliveryNo), po));
    }

    private void requireCollectable(Locked l) {
        requireStatus(l, DeliveryStatus.READY_FOR_PICKUP, "notReady");
        requireNoHold(l);
    }

    /**
     * 买家自助扫码取走（§5.4.1）：拿到锁后重新核对标签与归属，其余检查同店员交货；已取走的重复确认不再处理。
     *
     * @param selfBlock 自助特有的条件，返回不能自助的原因
     */
    void selfCollect(
            String deliveryNo,
            String labelHash,
            long buyerId,
            String device,
            java.util.function.BiFunction<PickupOrderRow, StoreView, String> selfBlock) {
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        Locked l = new Locked(d, find(deliveryNo, "FOR UPDATE"));
        if (!labelHash.equals(l.po.labelTokenHash) || l.po.buyerId != buyerId) {
            throw new BizException(FulfillmentError.FUL_PICKUP_LABEL_INVALID); // 等锁时标签已补打换新
        }
        if (l.po.handedOverAt != null) {
            requireCollected(l);
            return;
        }
        requireCollectable(l);
        if (expired(l.po, store(l.po.storeId), s.now())) {
            throw notAllowed("expiredBuyer"); // 逾期的由店员核对品质后交货
        }
        String block = selfBlock.apply(l.po, store(l.po.storeId));
        if (block != null) {
            throw notAllowed("self." + block);
        }
        deliver(l, SELF_SCAN, buyerId, trim(device));
    }

    /** 出库并签收（无运单包裹，同送装提货）：库存扣减、发货单、履约单与事件都在本事务内。 */
    private void deliver(Locked l, String method, long operatorId, String note) {
        Instant now = s.now();
        String packageNo = progress.insertUntrackedPackage(l.d, "pickup", now);
        if (packageNo == null || !progress.shipPackage(packageNo, now)) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        progress.deliverUntracked(l.d, now);
        PickupOrderRow po = l.po;
        po.handedOverAt = FulfillmentStore.ldt(now);
        po.handedMethod = method;
        po.handedBy = operatorId;
        po.handedNote = note;
        po.activeSeq = null;
        save(po);
        log.info("pickup handed over: delivery={} method={} operator={}", po.deliveryNo, method, operatorId);
    }

    // ================================================================ 保留期

    @Override
    @Transactional
    public Instant extend(DeskCommand cmd, int days) {
        Locked l = lock(cmd);
        requireStatus(l, DeliveryStatus.READY_FOR_PICKUP, "notReady");
        requireNoHold(l);
        int max = s.config.getInt(EXTEND_MAX, 7);
        if (days < 1 || l.po.extendedDays + days > max) {
            throw notAllowed("extendLimit", max);
        }
        l.po.extendedDays += days;
        Instant until = deadline(l.po, store(l.po.storeId));
        if (!until.isAfter(s.now())) {
            throw notAllowed("extendTooShort");
        }
        l.po.holdUntil = FulfillmentStore.ldt(until);
        l.po.remindedAt = null;
        l.po.expirePendingAt = null;
        save(l.po);
        return FulfillmentStore.instant(l.po.holdUntil);
    }

    @Override
    @Transactional
    public void confirmOnShelf(DeskCommand cmd) {
        Locked l = lock(cmd);
        requireStatus(l, DeliveryStatus.READY_FOR_PICKUP, "notReady");
        String cancelNo = l.po.cancelAftersaleNo;
        if (cancelNo == null) {
            throw notAllowed("noCancel"); // 逾期未取不退款
        }
        clearCancel(l.po);
        save(l.po);
        intercepts.resolveShelfCheck(cancelNo, true);
    }

    /** 售后或争议结束而货还没交：重新给一个完整的保留期；之前要求过的退款没有做成，一并撤销标记。 */
    void restartHold(String deliveryNo) {
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        if (!SHIP_MODE.equals(d.shipMode)
                || !OPEN.contains(d.status)
                || d.aftersaleHold != null
                || d.disputeHold != null) {
            return; // 还有另一项没结束，等它结束时再起算
        }
        PickupOrderRow po = find(deliveryNo, "FOR UPDATE");
        po.refundRequestedAt = null;
        po.refundReason = null;
        po.refundNote = null;
        clearCancel(po);
        boolean ready = DeliveryStatus.READY_FOR_PICKUP.name().equals(d.status);
        if (ready) {
            startHold(po, store(po.storeId), s.now());
        }
        save(po);
        if (ready) {
            publishReady(d, po, true);
        }
    }

    /** 扫到期与到期前提醒；每张单一个事务，单张失败不影响其他。 */
    int scan(int limit) {
        java.time.LocalDateTime now = s.nowLdt();
        List<PickupOrderRow> remind = pickups.selectList(new QueryWrapper<PickupOrderRow>()
                .isNull("reminded_at")
                .isNull("refund_requested_at")
                .gt("hold_until", now)
                .le("hold_until", now.plusHours(s.config.getInt(REMIND_HOURS, 24)))
                .inSql("delivery_no", COUNTING)
                .orderByAsc("hold_until")
                .last("LIMIT " + limit));
        List<PickupOrderRow> due = pickups.selectList(new QueryWrapper<PickupOrderRow>()
                .isNull("expire_pending_at")
                .isNull("refund_requested_at")
                .le("hold_until", now)
                .inSql("delivery_no", COUNTING)
                .orderByAsc("hold_until")
                .last("LIMIT " + limit));
        return FulfillmentStore.eachIsolated(
                        "pickup-remind",
                        remind,
                        r -> r.deliveryNo,
                        r -> tx.executeWithoutResult(t -> remind(r.deliveryNo)))
                + FulfillmentStore.eachIsolated(
                        "pickup-expiry",
                        due,
                        r -> r.deliveryNo,
                        r -> tx.executeWithoutResult(t -> expire(r.deliveryNo)));
    }

    private void remind(String deliveryNo) {
        Locked l = counting(deliveryNo);
        if (l == null || l.po.remindedAt != null || postponed(l.po)) {
            return;
        }
        l.po.remindedAt = s.nowLdt();
        save(l.po);
        s.publish(new PickupExpiring(
                DomainEvent.newEventId(),
                deliveryNo,
                s.now(),
                l.po.orderNo,
                l.po.buyerId,
                deliveryNo,
                l.po.storeName,
                FulfillmentStore.instant(l.po.holdUntil),
                s.bizCodeOfDelivery(l.d)));
    }

    private void expire(String deliveryNo) {
        Locked l = counting(deliveryNo);
        if (l == null || l.po.expirePendingAt != null || postponed(l.po)) {
            return;
        }
        // 不退款：进后台“待处理”由店员电话催领，并通知买家；仍可由店员交货或延长
        l.po.expirePendingAt = s.nowLdt();
        save(l.po);
        s.publish(new PickupOverdue(
                DomainEvent.newEventId(),
                deliveryNo,
                s.now(),
                l.po.orderNo,
                l.po.buyerId,
                deliveryNo,
                l.po.storeName,
                FulfillmentStore.instant(l.po.holdUntil),
                s.bizCodeOfDelivery(l.d)));
    }

    private Locked counting(String deliveryNo) {
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        PickupOrderRow po = find(deliveryNo, "FOR UPDATE");
        return DeliveryStatus.READY_FOR_PICKUP.name().equals(d.status)
                        && d.aftersaleHold == null
                        && d.disputeHold == null
                        && po.refundRequestedAt == null
                ? new Locked(d, po)
                : null;
    }

    /** 备好之后又加了停业日：按最新的营业时间顺延，本次不提醒也不到期。 */
    private boolean postponed(PickupOrderRow po) {
        Instant latest = deadline(po, store(po.storeId));
        if (!latest.isAfter(FulfillmentStore.instant(po.holdUntil))) {
            return false;
        }
        po.holdUntil = FulfillmentStore.ldt(latest);
        save(po);
        return true;
    }

    private void startHold(PickupOrderRow po, StoreView store, Instant now) {
        po.holdFrom = FulfillmentStore.ldt(now);
        po.holdDays = s.config.getInt(HOLD_DAYS, 7);
        po.extendedDays = 0;
        po.holdUntil = null;
        po.holdUntil = FulfillmentStore.ldt(deadline(po, store));
        po.remindedAt = null;
        po.expirePendingAt = null;
    }

    /** 最晚取货时间：停业日不计；营业时间后来改短的不提前，仍用已告知买家的时间。门店没有营业时间时按自然日。 */
    static Instant deadline(PickupOrderRow po, StoreView store) {
        Instant from = FulfillmentStore.instant(po.holdFrom);
        int days = po.holdDays + po.extendedDays;
        Instant until = store == null
                ? null
                : store.pickup().businessHours().holdDeadline(from, days, ZoneId.of(store.timezone()));
        if (until == null) {
            until = from.plus(Duration.ofDays(days));
        }
        Instant told = FulfillmentStore.instant(po.holdUntil);
        return told != null && told.isAfter(until) ? told : until;
    }

    private static boolean expired(PickupOrderRow po, StoreView store, Instant now) {
        return !now.isBefore(deadline(po, store));
    }

    private void requestRefund(Locked l, String reason, String note, List<Long> unsellable) {
        l.po.refundRequestedAt = s.nowLdt();
        l.po.refundReason = reason;
        l.po.refundNote = note;
        save(l.po);
        s.publish(new PickupRefundRequired(
                DomainEvent.newEventId(),
                l.d.deliveryNo,
                s.now(),
                l.d.orderNo,
                l.d.buyerId,
                l.d.sellerId,
                l.d.deliveryNo,
                reason,
                unsellable,
                s.bizCodeOfDelivery(l.d)));
    }

    @Override
    @Transactional(readOnly = true)
    public PickupContact contact(long sellerId, String deliveryNo) {
        PickupOrderRow po = find(deliveryNo);
        if (po == null || po.sellerId != sellerId) {
            throw new BizException(FulfillmentError.FUL_PICKUP_NOT_FOUND);
        }
        DeliveryOrderRow d = s.delivery(deliveryNo);
        if (!OPEN.contains(d.status)) {
            throw notAllowed("closed"); // 交货或取消后没有联系的理由
        }
        PostalAddressDto contact = s.decrypt(d.receiverSnapshot).address();
        return new PickupContact(contact == null ? null : contact.name(), contact == null ? null : contact.phone());
    }

    // ================================================================ 列表

    @Override
    @Transactional(readOnly = true)
    public PageResult<PickupRow> list(PickupQuery q) {
        PageQuery page = VirtualStore.orFirst(q.page());
        QueryWrapper<PickupOrderRow> w = new QueryWrapper<PickupOrderRow>().eq("seller_id", q.sellerId());
        w.eq(q.storeId() != null, "store_id", q.storeId());
        if (q.keyword() != null && !q.keyword().isBlank()) {
            String k = q.keyword().trim();
            Integer seq = parseNo(k);
            w.and(x -> x.eq("order_no", k).or(seq != null).eq(seq != null, "pickup_seq", seq));
        }
        switch (q.tab() == null ? "ALL" : q.tab()) {
            case "PREPARING" ->
                w.inSql("delivery_no", WITH_STATUS + "status = 'PENDING_PICKUP_PREP'")
                        .orderByAsc("expected_ready_at");
            case "READY" ->
                w.inSql("delivery_no", WITH_STATUS + "status = 'READY_FOR_PICKUP'")
                        .orderByAsc("hold_until");
            case "TO_CONFIRM" ->
                w.inSql("delivery_no", WITH_STATUS + "status = 'READY_FOR_PICKUP'")
                        .and(x -> x.isNotNull("cancel_requested_at")
                                .or(y -> y.inSql("delivery_no", COUNTING)
                                        .isNotNull("expire_pending_at")
                                        .isNull("refund_requested_at")))
                        .orderByAsc("hold_until");
            case "DONE" -> w.isNotNull("handed_over_at").orderByDesc("handed_over_at");
            default -> w.orderByDesc("created_at");
        }
        PageResult<PickupOrderRow> rows = VirtualStore.page(pickups, w.orderByDesc("id"), page);
        List<String> nos = rows.items().stream().map(r -> r.deliveryNo).toList();
        Map<String, DeliveryOrderRow> ds = s.deliveriesByNo(nos);
        Map<String, List<DeliveryItemRow>> items = nos.isEmpty()
                ? Map.of()
                : s
                        .deliveryItems
                        .selectList(new QueryWrapper<DeliveryItemRow>()
                                .in("delivery_no", nos)
                                .orderByAsc("id"))
                        .stream()
                        .collect(Collectors.groupingBy(i -> i.deliveryNo));
        Map<Long, StoreView> stores = new HashMap<>(
                merchants
                        .getStores(rows.items().stream()
                                .map(r -> r.storeId)
                                .distinct()
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(StoreView::id, Function.identity())));
        return rows.map(r -> {
            DeliveryOrderRow d = ds.get(r.deliveryNo);
            StoreView store = stores.get(r.storeId);
            return row(r, d, items.getOrDefault(r.deliveryNo, List.of()), store, block(r, d, store, r.storeId));
        });
    }

    private PickupRow row(
            PickupOrderRow po, DeliveryOrderRow d, List<DeliveryItemRow> items, StoreView store, String block) {
        PostalAddressDto contact = s.decrypt(d.receiverSnapshot).address();
        return new PickupRow(
                po.deliveryNo,
                po.orderNo,
                po.storeId,
                po.storeName,
                no(po.pickupSeq),
                DeliveryStatus.valueOf(d.status),
                po.packageCount,
                items.stream()
                        .map(i -> new PickupItem(i.itemId, i.title, new Quantity(i.quantity)))
                        .toList(),
                Money.of(po.payAmount, java.util.Currency.getInstance(po.currency)),
                contact == null ? null : contact.name(),
                contact == null ? null : PiiMasker.maskCnMobile(contact.phone()),
                FulfillmentStore.instant(po.expectedReadyAt),
                FulfillmentStore.instant(po.readyAt),
                po.holdFrom == null ? null : deadline(po, store),
                (po.expirePendingAt != null || po.cancelRequestedAt != null) && OPEN.contains(d.status),
                po.refundReason,
                EXPIRED.equals(block) ? null : block,
                FulfillmentStore.instant(po.handedOverAt),
                po.handedMethod,
                po.handedBy,
                po.handedNote,
                FulfillmentStore.instant(po.cancelRequestedAt),
                DeliveryStatus.READY_FOR_PICKUP.name().equals(d.status)
                        && po.refundRequestedAt == null
                        && expired(po, store, s.now()),
                po.dueAmount == null ? null : Money.of(po.dueAmount, java.util.Currency.getInstance(po.currency)));
    }

    String block(PickupOrderRow po, DeliveryOrderRow d, StoreView store, long storeId) {
        if (!OPEN.contains(d.status)) {
            return "CLOSED";
        }
        if (po.refundRequestedAt != null) {
            return "REFUNDING";
        }
        if (po.cancelRequestedAt != null) {
            return "CANCEL_REQUESTED";
        }
        if (d.aftersaleHold != null || d.disputeHold != null || Boolean.TRUE.equals(d.riskHold)) {
            return "HOLD";
        }
        if (!DeliveryStatus.READY_FOR_PICKUP.name().equals(d.status)) {
            return "NOT_READY";
        }
        if (po.storeId != storeId) {
            return "WRONG_STORE";
        }
        return expired(po, store, s.now()) ? EXPIRED : null;
    }

    // ================================================================ 工具

    /** 已锁住的发货单与它的自提单。 */
    private record Locked(DeliveryOrderRow d, PickupOrderRow po) {}

    private Locked lock(DeskCommand cmd) {
        PickupOrderRow po = find(cmd.deliveryNo());
        if (po == null || po.sellerId != cmd.sellerId()) {
            throw new BizException(FulfillmentError.FUL_PICKUP_NOT_FOUND);
        }
        DeliveryOrderRow d = s.deliveryForUpdate(cmd.deliveryNo());
        // 拿到锁后重读：等锁期间另一方可能已交货或要求退款
        return new Locked(d, find(cmd.deliveryNo(), "FOR UPDATE"));
    }

    private PickupOrderRow find(String deliveryNo) {
        return find(deliveryNo, "");
    }

    /** @param suffix 拿到发货单锁后的重读加 FOR UPDATE：语句不同，不会命中 MyBatis 一级缓存里等锁之前的旧行 */
    private PickupOrderRow find(String deliveryNo, String suffix) {
        return deliveryNo == null
                ? null
                : pickups.selectOne(new QueryWrapper<PickupOrderRow>()
                        .eq("delivery_no", deliveryNo)
                        .last(suffix));
    }

    private static void requireStatus(Locked l, DeliveryStatus want, String variant) {
        if (l.po.refundRequestedAt != null) {
            throw notAllowed("refunding");
        }
        if (!want.name().equals(l.d.status)) {
            throw notAllowed(variant);
        }
    }

    /** 已按逾期未取结案的不能再当作交货成功。 */
    private static void requireCollected(Locked l) {
        if (UNCOLLECTED.equals(l.po.handedMethod)) {
            throw notAllowed("closed");
        }
    }

    private static void requireNoHold(Locked l) {
        if (l.po.refundRequestedAt != null) {
            throw notAllowed("refunding");
        }
        if (l.d.aftersaleHold != null) {
            throw new BizException(FulfillmentError.FUL_AFTERSALE_HOLD);
        }
        requireNoDisputeOrRisk(l);
    }

    private static void requireNoDisputeOrRisk(Locked l) {
        if (l.d.disputeHold != null) {
            throw new BizException(FulfillmentError.FUL_DISPUTE_HOLD);
        }
        if (Boolean.TRUE.equals(l.d.riskHold)) {
            throw new BizException(FulfillmentError.FUL_RISK_HOLD);
        }
    }

    private static void clearCancel(PickupOrderRow po) {
        po.cancelAftersaleNo = null;
        po.cancelRequestedAt = null;
    }

    private void status(DeliveryOrderRow d, DeliveryStatus to) {
        int n = s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("status", to.name())
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("delivery_no", d.deliveryNo)
                        .eq("status", d.status)
                        .eq("version", d.version));
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        d.status = to.name();
    }

    /** 写回可变列；含置空，所以不用 updateById（它跳过 null）。 */
    private void save(PickupOrderRow po) {
        pickups.update(
                null,
                new UpdateWrapper<PickupOrderRow>()
                        .set("pickup_seq", po.pickupSeq)
                        .set("active_seq", po.activeSeq)
                        .set("package_count", po.packageCount)
                        .set("label_token_hash", po.labelTokenHash)
                        .set("code_hash", po.codeHash)
                        .set("code_cipher", po.codeCipher)
                        .set("self_service", po.selfService)
                        .set("ready_at", po.readyAt)
                        .set("ready_by", po.readyBy)
                        .set("hold_from", po.holdFrom)
                        .set("due_amount", po.dueAmount)
                        .set("hold_days", po.holdDays)
                        .set("extended_days", po.extendedDays)
                        .set("hold_until", po.holdUntil)
                        .set("reminded_at", po.remindedAt)
                        .set("expire_pending_at", po.expirePendingAt)
                        .set("cancel_aftersale_no", po.cancelAftersaleNo)
                        .set("cancel_requested_at", po.cancelRequestedAt)
                        .set("refund_requested_at", po.refundRequestedAt)
                        .set("refund_reason", po.refundReason)
                        .set("refund_note", po.refundNote)
                        .set("handed_over_at", po.handedOverAt)
                        .set("handed_method", po.handedMethod)
                        .set("handed_by", po.handedBy)
                        .set("handed_note", po.handedNote)
                        .set("updated_at", s.nowLdt())
                        .eq("id", po.id));
    }

    private void publishReady(DeliveryOrderRow d, PickupOrderRow po, boolean restarted) {
        s.publish(new PickupReady(
                DomainEvent.newEventId(),
                po.deliveryNo,
                s.now(),
                po.orderNo,
                po.buyerId,
                po.deliveryNo,
                po.storeName,
                FulfillmentStore.instant(po.holdUntil),
                restarted,
                s.bizCodeOfDelivery(d)));
    }

    StoreView store(long storeId) {
        List<StoreView> found = merchants.getStores(List.of(storeId));
        return found.isEmpty() ? null : found.getFirst();
    }

    /** 8 位取货码；同一哈希仍在用时重抽。 */
    private String newCode() {
        for (int i = 0; i < 5; i++) {
            String code = Hashes.randomDigits(8);
            if (pickups.selectCount(new QueryWrapper<PickupOrderRow>()
                            .eq("code_hash", keys.hmac(CODE_HMAC, code))
                            .isNotNull("active_seq"))
                    == 0) {
                return code;
            }
        }
        throw new BizException(CommonError.COMMON_CONFLICT);
    }

    private static PickupLabel label(PickupOrderRow po, String token) {
        return new PickupLabel(
                po.deliveryNo,
                no(po.pickupSeq),
                token,
                po.packageCount,
                FulfillmentStore.instant(po.holdUntil),
                Boolean.TRUE.equals(po.selfService) && po.dueAmount == null);
    }

    /** 序号 → 取货号：0 → A-001，999 → B-001。 */
    static String no(Integer seq) {
        return seq == null ? null : "%s-%03d".formatted(LETTERS.charAt(seq / 999), seq % 999 + 1);
    }

    static Integer parseNo(String no) {
        String v = no.trim().toUpperCase(java.util.Locale.ROOT);
        if (!v.matches("[A-HJ-NP-Z]-?\\d{3}") || v.endsWith("000")) {
            return null;
        }
        return LETTERS.indexOf(v.charAt(0)) * 999 + Integer.parseInt(v.substring(v.length() - 3)) - 1;
    }

    private static String last4(String phone) {
        String digits = phone == null ? "" : phone.replaceAll("\\D", "");
        return digits.length() < 4 ? null : digits.substring(digits.length() - 4);
    }

    private static String requireNote(String reason) {
        String v = trim(reason);
        if (v == null) {
            throw invalid("fulfillment.pickupReasonRequired");
        }
        return v;
    }

    private static String trim(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String t = v.trim();
        return t.length() > NOTE_MAX ? t.substring(0, NOTE_MAX) : t;
    }

    private static BizException invalid(String variant, Object... args) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, variant, args));
    }

    private static BizException notAllowed(String variant, Object... args) {
        return new BizException(
                FulfillmentError.FUL_PICKUP_NOT_ALLOWED,
                MessageText.variant(FulfillmentError.FUL_PICKUP_NOT_ALLOWED, variant, args));
    }
}
