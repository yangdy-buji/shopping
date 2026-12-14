package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.CredentialPoolLow;
import com.yuanyuan.events.fulfillment.FulfillmentFailed;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentView;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.VirtualConfig;
import com.yuanyuan.fulfillment.domain.FulfillmentOrderStatus;
import com.yuanyuan.fulfillment.domain.VirtualRefundMath;
import com.yuanyuan.fulfillment.domain.VoucherState;
import com.yuanyuan.fulfillment.infrastructure.CredentialDeliveryRow;
import com.yuanyuan.fulfillment.infrastructure.CredentialPoolRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.VoucherRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/**
 * 虚拟子单发券 / 发凭证（Fulfillment SPI 的 VOUCHER、CREDENTIAL 实现；迭代 5 切片 5A，变更 iteration-5 #2–#4）。
 *
 * <p>fulfill 在交易 OrderPaid 监听里调用（与实物同一入口，幂等键 (orderNo, periodNo, type)）：建履约单与行（保存配置快照），
 * 服务券按每份一张券生成（券号、8 位备用码、有效期、门店范围、分摊实付）；凭证从库存池 FOR UPDATE SKIP LOCKED 分配每份一条。
 * 全部成功 → FULFILLED 并发 FulfillmentSucceeded；凭证池不足 → FAILED 并发 FulfillmentFailed，按退避自动重试
 * （{@link #retry}），超过上限转人工（管理后台“凭证池”的异常队列）。写方法须在事务内调用。
 */
@Component
class VirtualFulfiller {

    private static final Logger log = LoggerFactory.getLogger(VirtualFulfiller.class);
    static final String NO_POOL = FulfillmentError.FUL_CREDENTIAL_POOL_EMPTY.name();

    private final VirtualStore v;

    VirtualFulfiller(VirtualStore v) {
        this.v = v;
    }

    FulfillmentView fulfill(FulfillCommand cmd, FulfillmentType type) {
        Instant now = v.s.now();
        FulfillmentOrderRow fo = new FulfillmentOrderRow();
        fo.id = v.s.ids.nextId();
        fo.fulfillmentNo = "FO" + fo.id;
        fo.orderNo = cmd.orderNo();
        fo.parentOrderNo = cmd.parentOrderNo();
        fo.bizCode = cmd.bizCode();
        fo.sellerId = cmd.sellerId();
        fo.buyerId = cmd.buyerId();
        fo.fulfillmentType = type;
        fo.periodNo = cmd.periodNo();
        fo.deliveryBy = DeliveryBy.PLATFORM;
        fo.status = FulfillmentOrderStatus.IN_PROGRESS.name();
        fo.retryCount = 0;
        fo.version = 0;
        fo.createdAt = FulfillmentStore.ldt(now);
        fo.updatedAt = fo.createdAt;
        v.s.orders.insert(fo);
        List<FulfillmentItemRow> rows = new ArrayList<>();
        for (FulfillmentLineDto l : cmd.lines()) {
            FulfillmentItemRow i = new FulfillmentItemRow();
            i.id = v.s.ids.nextId();
            i.fulfillmentNo = fo.fulfillmentNo;
            i.itemId = l.itemId();
            i.offerId = l.offerId();
            i.productId = l.productId();
            i.itemType = l.itemType() == null ? "GOODS" : l.itemType();
            i.parentItemId = l.parentItemId();
            i.quantity = l.quantity().value();
            i.title = l.title() == null ? "Item " + l.itemId() : FulfillmentStore.truncate(l.title(), 255);
            i.payAmount =
                    l.payAmount() == null ? BigDecimal.ZERO : l.payAmount().amount();
            i.fulfillmentConfig = l.fulfillmentConfig() == null ? null : FulfillmentStore.json(l.fulfillmentConfig());
            v.items.insert(i);
            rows.add(i);
        }
        String phoneHash = phoneLast4Hash(cmd.buyerPhone());
        attempt(fo, rows, phoneHash, now);
        return new FulfillmentView(fo.fulfillmentNo, fo.orderNo, fo.periodNo, type, fo.status, List.of());
    }

    /** 自动 / 人工重试失败的虚拟履约（凭证池补货后）；只处理 FAILED。返回是否成功。 */
    boolean retry(FulfillmentOrderRow fo) {
        if (!FulfillmentOrderStatus.FAILED.name().equals(fo.status)) {
            return false;
        }
        List<FulfillmentItemRow> rows = v.items.selectList(new QueryWrapper<FulfillmentItemRow>()
                .eq("fulfillment_no", fo.fulfillmentNo)
                .orderByAsc("id"));
        attempt(fo, rows, null, v.s.now());
        return FulfillmentOrderStatus.FULFILLED.name().equals(fo.status);
    }

    /**
     * 虚拟履约一次尝试：下单快照里的虚拟配置不合法时直接转人工（不再重试）。服务券按件发券（交付件数为券数，有效期取最早到期的一张），
     * 数字凭证从凭证池发放（池里不够时记失败等重试）。成功后履约单按 version 条件更新为已履约，发 FulfillmentSucceeded。
     */
    private void attempt(FulfillmentOrderRow fo, List<FulfillmentItemRow> rows, String phoneHash, Instant now) {
        List<FulfillmentItemRow> goods = rows.stream()
                .filter(r -> !"SERVICE".equals(r.itemType) && r.quantity.signum() > 0)
                .toList();
        for (FulfillmentItemRow r : goods) {
            if (!VirtualConfig.validate(fo.fulfillmentType, config(r)).isEmpty()) {
                // 下单快照里的配置不合法（商品配置被绕过）：不重试，直接转人工
                fo.retryCount = v.maxRetries();
                markFailed(fo, FulfillmentError.FUL_CONFIG_INVALID.name(), now);
                return;
            }
        }
        int units;
        Instant validTo = null;
        if (fo.fulfillmentType == FulfillmentType.VOUCHER) {
            units = 0;
            for (FulfillmentItemRow r : goods) {
                for (VoucherRow vr : issueVouchers(fo, r, phoneHash, now)) {
                    units++;
                    Instant to = FulfillmentStore.instant(vr.validTo);
                    validTo = validTo == null || to.isBefore(validTo) ? to : validTo;
                }
            }
        } else {
            Integer issued = issueCredentials(fo, goods, now);
            if (issued == null) {
                markFailed(fo, NO_POOL, now);
                return;
            }
            units = issued;
        }
        LocalDateTime at = FulfillmentStore.ldt(now);
        int n = v.s.orders.update(
                null,
                new UpdateWrapper<FulfillmentOrderRow>()
                        .eq("id", fo.id)
                        .eq("version", fo.version)
                        .set("status", FulfillmentOrderStatus.FULFILLED.name())
                        .set("fulfilled_at", at)
                        .set("next_retry_at", null)
                        .set("version", fo.version + 1)
                        .set("updated_at", at));
        if (n == 0) {
            throw new IllegalStateException("fulfillment order changed concurrently: " + fo.fulfillmentNo);
        }
        fo.status = FulfillmentOrderStatus.FULFILLED.name();
        fo.version = fo.version + 1;
        fo.fulfilledAt = at;
        v.s.publish(new FulfillmentSucceeded(
                DomainEvent.newEventId(),
                fo.orderNo,
                now,
                fo.fulfillmentNo,
                fo.orderNo,
                fo.parentOrderNo,
                fo.buyerId,
                fo.sellerId,
                fo.periodNo,
                fo.fulfillmentType,
                now,
                units,
                validTo,
                goods.stream()
                        .map(r -> new FulfillmentSucceeded.Line(
                                r.itemId,
                                r.offerId,
                                r.productId,
                                r.title,
                                Money.of(r.payAmount.toPlainString(), SiteContext.currency())))
                        .toList(),
                fo.bizCode));
    }

    // ---------------- 服务券 ----------------

    private List<VoucherRow> issueVouchers(
            FulfillmentOrderRow fo, FulfillmentItemRow r, String phoneHash, Instant now) {
        VirtualConfig.Voucher cfg = VirtualConfig.voucher(config(r));
        int qty = r.quantity.intValueExact();
        List<BigDecimal> pays = VirtualRefundMath.split(r.payAmount, qty);
        Instant validTo = cfg.validToFrom(FulfillmentStore.instant(fo.createdAt));
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("all", cfg.allStores());
        scope.put("storeIds", cfg.storeIds());
        List<VoucherRow> out = new ArrayList<>();
        for (int seq = 1; seq <= qty; seq++) {
            VoucherRow vr = new VoucherRow();
            vr.id = v.s.ids.nextId();
            vr.voucherNo = "VC" + vr.id;
            vr.fulfillmentNo = fo.fulfillmentNo;
            vr.orderNo = fo.orderNo;
            vr.itemId = r.itemId;
            vr.unitSeq = seq;
            vr.buyerId = fo.buyerId;
            vr.sellerId = fo.sellerId;
            vr.offerId = r.offerId;
            vr.productId = r.productId;
            vr.title = r.title;
            vr.totalUses = cfg.totalUses();
            vr.usedUses = 0;
            vr.frozenUses = 0;
            vr.refundedUses = 0;
            vr.expiredUses = 0;
            vr.payAmount = pays.get(seq - 1);
            vr.refundedAmount = BigDecimal.ZERO;
            vr.currency = SiteContext.currencyCode();
            vr.status = VoucherState.UNUSED;
            vr.refundPolicy = cfg.refundPolicy().name();
            vr.maxUsesPerRedemption = cfg.maxUsesPerRedemption();
            vr.validFrom = FulfillmentStore.ldt(now);
            vr.validTo = FulfillmentStore.ldt(validTo);
            vr.storeScope = FulfillmentStore.json(scope);
            String code = backupCode();
            vr.backupCodeHash = v.hmac("voucher-backup", code);
            vr.backupCodeCipher = v.encrypt(code);
            vr.phoneLast4Hash = phoneHash;
            vr.version = 0;
            vr.createdAt = FulfillmentStore.ldt(now);
            vr.updatedAt = vr.createdAt;
            v.vouchers.insert(vr);
            out.add(vr);
        }
        return out;
    }

    /** 8 位数字备用码（同一哈希仍有可核销券时重抽，避免查券歧义）。 */
    private String backupCode() {
        for (int i = 0; i < 5; i++) {
            String code = Hashes.randomDigits(8);
            Long n = v.vouchers.selectCount(new QueryWrapper<VoucherRow>()
                    .eq("backup_code_hash", v.hmac("voucher-backup", code))
                    .in("status", VoucherState.UNUSED, VoucherState.PARTIALLY_USED));
            if (n == null || n == 0) {
                return code;
            }
        }
        throw new IllegalStateException("could not allocate a unique backup code");
    }

    String phoneLast4Hash(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        return digits.length() < 4 ? null : v.hmac("voucher-phone", digits.substring(digits.length() - 4));
    }

    // ---------------- 凭证 ----------------

    /** 从库存池分配全部份数；任一行不足返回 null（本次不分配任何一条，事务内已加的锁随提交释放）。 */
    private Integer issueCredentials(FulfillmentOrderRow fo, List<FulfillmentItemRow> goods, Instant now) {
        Map<FulfillmentItemRow, List<CredentialPoolRow>> picked = new LinkedHashMap<>();
        for (FulfillmentItemRow r : goods) {
            int qty = r.quantity.intValueExact();
            List<CredentialPoolRow> rows = v.pool.lockAvailable(r.offerId, qty);
            if (rows.size() < qty) {
                log.warn(
                        "credential pool short: order={} offer={} need={} got={}",
                        fo.orderNo,
                        r.offerId,
                        qty,
                        rows.size());
                return null;
            }
            picked.put(r, rows);
        }
        LocalDateTime at = FulfillmentStore.ldt(now);
        int units = 0;
        for (Map.Entry<FulfillmentItemRow, List<CredentialPoolRow>> e : picked.entrySet()) {
            FulfillmentItemRow r = e.getKey();
            VirtualConfig.Credential cfg = VirtualConfig.credential(config(r));
            List<BigDecimal> pays =
                    VirtualRefundMath.split(r.payAmount, e.getValue().size());
            int seq = 0;
            for (CredentialPoolRow p : e.getValue()) {
                if (v.pool.allocate(p.id, fo.orderNo, r.itemId, at) == 0) {
                    throw new IllegalStateException("credential allocated concurrently: pool=" + p.id);
                }
                CredentialDeliveryRow d = new CredentialDeliveryRow();
                d.id = v.s.ids.nextId();
                d.deliveryNo = "CD" + d.id;
                d.fulfillmentNo = fo.fulfillmentNo;
                d.orderNo = fo.orderNo;
                d.itemId = r.itemId;
                d.unitSeq = ++seq;
                d.buyerId = fo.buyerId;
                d.sellerId = fo.sellerId;
                d.offerId = r.offerId;
                d.title = r.title;
                d.source = VirtualConfig.CredentialSource.POOL.name();
                d.credentialRef = String.valueOf(p.id);
                d.channel = cfg.delivery().name();
                d.payAmount = pays.get(seq - 1);
                d.refundedAmount = BigDecimal.ZERO;
                d.currency = SiteContext.currencyCode();
                d.status = "SENT";
                d.sentAt = at;
                d.viewCount = 0;
                d.version = 0;
                d.createdAt = at;
                d.updatedAt = at;
                v.credentials.insert(d);
                units++;
            }
            alertIfLow(fo.sellerId, r.offerId, cfg.lowStockThreshold(), now);
        }
        return units;
    }

    void alertIfLow(long sellerId, long offerId, int threshold, Instant now) {
        int available = v.pool.available(offerId);
        if (available > threshold) {
            return;
        }
        // 不用 INSERT … ON DUPLICATE KEY UPDATE：驱动按 found-rows 计数时“未变化”也返回 1，会每次都提醒
        LocalDateTime at = FulfillmentStore.ldt(now);
        if (v.pool.moveAlert(offerId, v.s.today(), at) == 1 || v.pool.insertAlert(offerId, v.s.today(), at) == 1) {
            v.s.publish(new CredentialPoolLow(
                    DomainEvent.newEventId(),
                    String.valueOf(offerId),
                    now,
                    sellerId,
                    offerId,
                    available,
                    threshold,
                    FulfillmentStore.NO_BIZ_CODE));
        }
    }

    private void markFailed(FulfillmentOrderRow fo, String error, Instant now) {
        int retries = (fo.retryCount == null ? 0 : fo.retryCount) + 1;
        boolean manual = retries >= v.maxRetries();
        LocalDateTime at = FulfillmentStore.ldt(now);
        LocalDateTime next = manual ? null : FulfillmentStore.ldt(now.plus(v.retryBackoff()));
        int n = v.s.orders.update(
                null,
                new UpdateWrapper<FulfillmentOrderRow>()
                        .eq("id", fo.id)
                        .eq("version", fo.version)
                        .set("status", FulfillmentOrderStatus.FAILED.name())
                        .set("retry_count", retries)
                        .set("next_retry_at", next)
                        .set("last_error", error)
                        .set("version", fo.version + 1)
                        .set("updated_at", at));
        if (n == 0) {
            throw new IllegalStateException("fulfillment order changed concurrently: " + fo.fulfillmentNo);
        }
        fo.status = FulfillmentOrderStatus.FAILED.name();
        fo.version = fo.version + 1;
        fo.retryCount = retries;
        fo.nextRetryAt = next;
        fo.lastError = error;
        v.s.publish(new FulfillmentFailed(
                DomainEvent.newEventId(),
                fo.orderNo,
                now,
                fo.fulfillmentNo,
                fo.orderNo,
                fo.sellerId,
                fo.fulfillmentType,
                error,
                retries,
                manual,
                fo.bizCode));
    }

    static Map<String, Object> config(FulfillmentItemRow r) {
        if (r.fulfillmentConfig == null || r.fulfillmentConfig.isBlank()) {
            return Map.of();
        }
        return FulfillmentStore.JSON.readValue(r.fulfillmentConfig, new TypeReference<Map<String, Object>>() {});
    }
}
