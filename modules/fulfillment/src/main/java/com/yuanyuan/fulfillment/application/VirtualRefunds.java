package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FreezeCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLine;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLineResult;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.QuoteRefundQuery;
import com.yuanyuan.fulfillment.api.FulfillmentApi.RefundAsk;
import com.yuanyuan.fulfillment.api.FulfillmentApi.RefundBlock;
import com.yuanyuan.fulfillment.api.FulfillmentApi.RefundQuoteView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.RevokeCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.VirtualOrderState;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.VirtualConfig;
import com.yuanyuan.fulfillment.domain.FulfillmentOrderStatus;
import com.yuanyuan.fulfillment.domain.VirtualRefundMath;
import com.yuanyuan.fulfillment.domain.VoucherState;
import com.yuanyuan.fulfillment.infrastructure.CredentialDeliveryRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.VirtualRefundFreezeRow;
import com.yuanyuan.fulfillment.infrastructure.VoucherRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 虚拟商品退款协作（Fulfillment SPI quoteRefund / freezeForRefund / revoke / unfreeze；专题“虚拟商品与租赁”“按比例退款”“售后”；
 * 迭代 5 切片 5A，变更 iteration-5 #14–#18）与交付事实（virtualState）、发放前取消（interceptVirtual）。
 *
 * <p>冻结按售后单逐张券 / 逐份凭证登记 virtual_refund_freeze（金额在冻结时定下），revoke / unfreeze 只处理该售后单的登记，幂等。
 */
@Component
class VirtualRefunds {

    static final String FROZEN = "FROZEN";
    static final String REVOKED = "REVOKED";
    static final String UNFROZEN = "UNFROZEN";

    private final VirtualStore v;

    VirtualRefunds(VirtualStore v) {
        this.v = v;
    }

    FulfillmentOrderRow virtualOrder(String orderNo) {
        return v.s.orders.selectOne(new QueryWrapper<FulfillmentOrderRow>()
                .eq("order_no", orderNo)
                .in("fulfillment_type", FulfillmentType.VOUCHER.name(), FulfillmentType.CREDENTIAL.name())
                .last("LIMIT 1"));
    }

    // ================================================================ 报价与冻结

    RefundQuoteView quote(QuoteRefundQuery q) {
        return plan(q.orderNo(), q.itemId(), q.ask(), false).quote();
    }

    @Transactional
    RefundQuoteView freeze(FreezeCommand cmd) {
        List<VirtualRefundFreezeRow> prior = freezesOf(cmd.aftersaleNo()).stream()
                .filter(f -> f.itemId == cmd.itemId())
                .toList();
        if (!prior.isEmpty()) {
            return quoteOf(prior);
        }
        Plan p = plan(cmd.orderNo(), cmd.itemId(), cmd.ask(), cmd.override());
        RefundQuoteView q = p.quote();
        if (!q.refundable()) {
            throw new BizException(
                    FulfillmentError.FUL_REFUND_NOT_ALLOWED,
                    MessageText.variant(
                            FulfillmentError.FUL_REFUND_NOT_ALLOWED, q.block().name()));
        }
        LocalDateTime now = v.s.nowLdt();
        for (Part part : p.parts()) {
            if (part.voucher() != null) {
                VoucherRow x = part.voucher();
                VoucherState st = VirtualStore.state(x);
                st.freeze(part.uses());
                v.save(x, st, now);
            } else {
                CredentialDeliveryRow d = part.credential();
                int n = v.credentials.update(
                        null,
                        new UpdateWrapper<CredentialDeliveryRow>()
                                .eq("id", d.id)
                                .eq("version", d.version)
                                .set("status", "REFUNDING")
                                .set("refund_from", d.status)
                                .set("version", d.version + 1)
                                .set("updated_at", now));
                if (n == 0) {
                    throw new BizException(CommonError.COMMON_CONFLICT);
                }
            }
            VirtualRefundFreezeRow f = new VirtualRefundFreezeRow();
            f.id = v.s.ids.nextId();
            f.aftersaleNo = cmd.aftersaleNo();
            f.orderNo = cmd.orderNo();
            f.itemId = cmd.itemId();
            f.refType = part.voucher() != null ? "VOUCHER" : "CREDENTIAL";
            f.refNo = part.voucher() != null ? part.voucher().voucherNo : part.credential().deliveryNo;
            f.uses = part.uses();
            f.amount = part.amount();
            f.currency = SiteContext.currencyCode();
            f.status = FROZEN;
            f.createdAt = now;
            f.updatedAt = now;
            v.freezes.insert(f);
        }
        return q;
    }

    @Transactional
    void revoke(RevokeCommand cmd) {
        LocalDateTime now = v.s.nowLdt();
        String orderNo = null;
        for (VirtualRefundFreezeRow f : freezesOf(cmd.aftersaleNo())) {
            if (!FROZEN.equals(f.status)) {
                continue;
            }
            orderNo = f.orderNo;
            if ("VOUCHER".equals(f.refType)) {
                VoucherRow x = v.requireVoucher(f.refNo);
                VoucherState st = VirtualStore.state(x);
                st.confirmRefund(f.uses);
                x.refundedAmount = x.refundedAmount.add(f.amount);
                v.save(x, st, now);
            } else {
                CredentialDeliveryRow d = v.credential(f.refNo);
                int n = v.credentials.update(
                        null,
                        new UpdateWrapper<CredentialDeliveryRow>()
                                .eq("id", d.id)
                                .eq("status", "REFUNDING")
                                .set("status", "VOIDED")
                                .set("refunded_amount", d.refundedAmount.add(f.amount))
                                .set("version", d.version + 1)
                                .set("updated_at", now));
                if (n == 0) {
                    throw new BizException(CommonError.COMMON_CONFLICT);
                }
                v.pool.voidFrom(Long.parseLong(d.credentialRef), "ALLOCATED", now);
            }
            mark(f, REVOKED, now);
        }
        if (orderNo != null) {
            refreshOrderStatus(orderNo, now);
        }
    }

    @Transactional
    void unfreeze(String aftersaleNo) {
        LocalDateTime now = v.s.nowLdt();
        for (VirtualRefundFreezeRow f : freezesOf(aftersaleNo)) {
            if (!FROZEN.equals(f.status)) {
                continue;
            }
            if ("VOUCHER".equals(f.refType)) {
                VoucherRow x = v.requireVoucher(f.refNo);
                VoucherState st = VirtualStore.state(x);
                st.unfreeze(f.uses);
                v.save(x, st, now);
            } else {
                CredentialDeliveryRow d = v.credential(f.refNo);
                v.credentials.update(
                        null,
                        new UpdateWrapper<CredentialDeliveryRow>()
                                .eq("id", d.id)
                                .eq("status", "REFUNDING")
                                .set("status", d.refundFrom == null ? "SENT" : d.refundFrom)
                                .set("refund_from", null)
                                .set("version", d.version + 1)
                                .set("updated_at", now));
            }
            mark(f, UNFROZEN, now);
        }
    }

    private void mark(VirtualRefundFreezeRow f, String status, LocalDateTime now) {
        int n = v.freezes.update(
                null,
                new UpdateWrapper<VirtualRefundFreezeRow>()
                        .eq("id", f.id)
                        .eq("status", FROZEN)
                        .set("status", status)
                        .set("updated_at", now));
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
    }

    private List<VirtualRefundFreezeRow> freezesOf(String aftersaleNo) {
        return v.freezes.selectList(new QueryWrapper<VirtualRefundFreezeRow>()
                .eq("aftersale_no", aftersaleNo)
                .orderByAsc("id"));
    }

    private static RefundQuoteView quoteOf(List<VirtualRefundFreezeRow> rows) {
        BigDecimal amount = BigDecimal.ZERO;
        int uses = 0;
        int qty = 0;
        boolean voucher = "VOUCHER".equals(rows.getFirst().refType);
        for (VirtualRefundFreezeRow f : rows) {
            amount = amount.add(f.amount);
            uses += f.uses;
            qty += voucher ? 0 : 1;
        }
        return new RefundQuoteView(
                true,
                Money.of(amount, SiteContext.currency()),
                uses,
                Quantity.of(qty),
                null,
                voucher ? FulfillmentType.VOUCHER : FulfillmentType.CREDENTIAL);
    }

    /** 全部权益已撤销 → REVOKED，部分 → PARTIALLY_REVOKED（只在已发放后改）。 */
    private void refreshOrderStatus(String orderNo, LocalDateTime now) {
        FulfillmentOrderRow fo = virtualOrder(orderNo);
        if (fo == null) {
            return;
        }
        boolean all;
        if (fo.fulfillmentType == FulfillmentType.VOUCHER) {
            all = v.vouchersOf(orderNo).stream().allMatch(x -> VoucherState.REFUNDED.equals(x.status));
        } else {
            all = v.credentialsOf(orderNo).stream().allMatch(d -> "VOIDED".equals(d.status));
        }
        v.s.orders.update(
                null,
                new UpdateWrapper<FulfillmentOrderRow>()
                        .eq("id", fo.id)
                        .set(
                                "status",
                                (all ? FulfillmentOrderStatus.REVOKED : FulfillmentOrderStatus.PARTIALLY_REVOKED)
                                        .name())
                        .set("version", fo.version + 1)
                        .set("updated_at", now));
    }

    // ================================================================ 计算

    /** 本次退款落到的一张券（uses）或一份凭证，以及金额。 */
    record Part(VoucherRow voucher, CredentialDeliveryRow credential, int uses, BigDecimal amount) {}

    record Plan(RefundQuoteView quote, List<Part> parts) {}

    private Plan plan(String orderNo, long itemId, RefundAsk ask, boolean override) {
        RefundAsk a = ask == null ? RefundAsk.allRemaining() : ask;
        FulfillmentOrderRow fo = virtualOrder(orderNo);
        if (fo == null) {
            boolean physical =
                    v.s.orders.selectCount(new QueryWrapper<FulfillmentOrderRow>().eq("order_no", orderNo)) > 0;
            return blocked(physical ? RefundBlock.NOT_VIRTUAL : RefundBlock.NOT_ISSUED, null);
        }
        if (fo.fulfillmentType == FulfillmentType.VOUCHER) {
            return voucherPlan(fo, itemId, a, override);
        }
        return credentialPlan(fo, itemId, a, override);
    }

    private Plan voucherPlan(FulfillmentOrderRow fo, long itemId, RefundAsk a, boolean override) {
        List<VoucherRow> list = v.vouchersOf(fo.orderNo).stream()
                .filter(x -> x.itemId == itemId)
                .toList();
        if (list.isEmpty()) {
            return blocked(RefundBlock.NOT_ISSUED, FulfillmentType.VOUCHER);
        }
        Map<String, BigDecimal> pending = pendingAmounts(fo.orderNo, itemId);
        int remaining =
                list.stream().mapToInt(x -> VirtualStore.state(x).remaining()).sum();
        int want = a.uses() == null ? remaining : Math.min(a.uses(), remaining);
        if (remaining == 0 || want <= 0) {
            return blocked(RefundBlock.NOTHING_LEFT, FulfillmentType.VOUCHER);
        }
        List<VoucherRow> order = new ArrayList<>(list);
        // 先退核销最少的券（整张未用的券优先整张退）
        order.sort(Comparator.<VoucherRow>comparingInt(x -> x.usedUses).thenComparing(x -> -x.unitSeq));
        List<Part> parts = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        int need = want;
        for (VoucherRow x : order) {
            if (need == 0) {
                break;
            }
            VoucherState st = VirtualStore.state(x);
            int take = Math.min(st.remaining(), need);
            if (take == 0) {
                continue;
            }
            BigDecimal refundedAmount = x.refundedAmount.add(pending.getOrDefault(x.voucherNo, BigDecimal.ZERO));
            BigDecimal amount = VirtualRefundMath.voucherRefund(
                    x.payAmount,
                    refundedAmount,
                    x.totalUses,
                    x.usedUses,
                    x.expiredUses,
                    x.refundedUses + x.frozenUses,
                    take);
            parts.add(new Part(x, null, take, amount));
            total = total.add(amount);
            need -= take;
        }
        boolean nonRefundable = VirtualConfig.RefundPolicy.NON_REFUNDABLE.name().equals(list.getFirst().refundPolicy);
        RefundBlock block = nonRefundable && !override ? RefundBlock.NON_REFUNDABLE : null;
        return new Plan(
                new RefundQuoteView(
                        block == null,
                        Money.of(total, SiteContext.currency()),
                        want,
                        Quantity.ZERO,
                        block,
                        FulfillmentType.VOUCHER),
                parts);
    }

    /**
     * 数字凭证行的退款方案：优先退未查看的凭证；只剩已查看的时可以退但标 CREDENTIAL_VIEWED（不能直接退），override 时已查看的也算可退且不标。
     * 按请求数量（缺省全部可退）从发放序号小的起选，退款总额按该行实付、已退与退款中的金额及已退件数算出，再逐件分摊（最后一件取余额）。
     * 没有发放或没有可退的返回对应的阻断原因。
     */
    private Plan credentialPlan(FulfillmentOrderRow fo, long itemId, RefundAsk a, boolean override) {
        List<CredentialDeliveryRow> list = v.credentialsOf(fo.orderNo).stream()
                .filter(d -> d.itemId == itemId)
                .toList();
        if (list.isEmpty()) {
            return blocked(RefundBlock.NOT_ISSUED, FulfillmentType.CREDENTIAL);
        }
        List<CredentialDeliveryRow> unviewed =
                list.stream().filter(d -> "SENT".equals(d.status)).toList();
        List<CredentialDeliveryRow> viewed =
                list.stream().filter(d -> "VIEWED".equals(d.status)).toList();
        RefundBlock block = null;
        List<CredentialDeliveryRow> eligible = new ArrayList<>(unviewed);
        if (unviewed.isEmpty() && !viewed.isEmpty()) {
            block = override ? null : RefundBlock.CREDENTIAL_VIEWED;
            eligible.addAll(viewed);
        } else if (override) {
            eligible.addAll(viewed);
        }
        if (eligible.isEmpty()) {
            return blocked(RefundBlock.NOTHING_LEFT, FulfillmentType.CREDENTIAL);
        }
        eligible.sort(Comparator.comparingInt(d -> d.unitSeq));
        int want = a.quantity() == null
                ? eligible.size()
                : Math.min(a.quantity().value().intValue(), eligible.size());
        if (want <= 0) {
            return blocked(RefundBlock.NOTHING_LEFT, FulfillmentType.CREDENTIAL);
        }
        BigDecimal linePay = BigDecimal.ZERO;
        BigDecimal lineRefunded = BigDecimal.ZERO;
        int refundedUnits = 0;
        Map<String, BigDecimal> pending = pendingAmounts(fo.orderNo, itemId);
        for (CredentialDeliveryRow d : list) {
            linePay = linePay.add(d.payAmount);
            lineRefunded = lineRefunded.add(d.refundedAmount).add(pending.getOrDefault(d.deliveryNo, BigDecimal.ZERO));
            if ("VOIDED".equals(d.status) || "REFUNDING".equals(d.status)) {
                refundedUnits++;
            }
        }
        BigDecimal total = VirtualRefundMath.credentialRefund(linePay, lineRefunded, list.size(), refundedUnits, want);
        List<Part> parts = new ArrayList<>();
        BigDecimal left = total;
        List<CredentialDeliveryRow> chosen = eligible.subList(0, want);
        for (int i = 0; i < chosen.size(); i++) {
            CredentialDeliveryRow d = chosen.get(i);
            BigDecimal share = i == chosen.size() - 1 ? left : d.payAmount.min(left);
            left = left.subtract(share);
            parts.add(new Part(null, d, 0, share));
        }
        return new Plan(
                new RefundQuoteView(
                        block == null,
                        Money.of(total, SiteContext.currency()),
                        0,
                        Quantity.of(want),
                        block,
                        FulfillmentType.CREDENTIAL),
                parts);
    }

    /** 其他售后单冻结中（未撤销 / 解冻）的金额，按券号 / 发放号。 */
    private Map<String, BigDecimal> pendingAmounts(String orderNo, long itemId) {
        Map<String, BigDecimal> out = new HashMap<>();
        for (VirtualRefundFreezeRow f : v.freezes.selectList(new QueryWrapper<VirtualRefundFreezeRow>()
                .eq("order_no", orderNo)
                .eq("item_id", itemId)
                .eq("status", FROZEN))) {
            out.merge(f.refNo, f.amount, BigDecimal::add);
        }
        return out;
    }

    private static Plan blocked(RefundBlock block, FulfillmentType type) {
        return new Plan(
                new RefundQuoteView(false, Money.zero(SiteContext.currency()), 0, Quantity.ZERO, block, type),
                List.of());
    }

    // ================================================================ 交付事实

    VirtualOrderState state(String orderNo) {
        FulfillmentOrderRow fo = virtualOrder(orderNo);
        if (fo == null) {
            return null;
        }
        boolean issued = fo.fulfilledAt != null;
        boolean valueDelivered;
        boolean settled;
        int units;
        int autoCompleteDays = 0;
        if (fo.fulfillmentType == FulfillmentType.VOUCHER) {
            List<VoucherRow> list = v.vouchersOf(orderNo);
            units = list.size();
            valueDelivered = list.stream().anyMatch(x -> x.usedUses > 0);
            settled = issued
                    && !list.isEmpty()
                    && list.stream().allMatch(x -> VirtualStore.state(x).settled());
        } else {
            List<CredentialDeliveryRow> list = v.credentialsOf(orderNo);
            units = list.size();
            valueDelivered = list.stream().anyMatch(d -> d.firstViewedAt != null);
            settled = issued
                    && !list.isEmpty()
                    && list.stream().allMatch(d -> "VIEWED".equals(d.status) || "VOIDED".equals(d.status));
            autoCompleteDays = autoCompleteDays(fo);
        }
        return new VirtualOrderState(
                orderNo,
                fo.fulfillmentType,
                fo.status,
                issued,
                valueDelivered,
                settled,
                units,
                FulfillmentStore.instant(fo.fulfilledAt),
                autoCompleteDays);
    }

    private int autoCompleteDays(FulfillmentOrderRow fo) {
        int days = 3;
        for (FulfillmentItemRow r :
                v.items.selectList(new QueryWrapper<FulfillmentItemRow>().eq("fulfillment_no", fo.fulfillmentNo))) {
            Map<String, Object> cfg = VirtualFulfiller.config(r);
            if (VirtualConfig.validate(FulfillmentType.CREDENTIAL, cfg).isEmpty()) {
                days = Math.max(days, VirtualConfig.credential(cfg).autoCompleteDays());
            }
        }
        return days;
    }

    Map<Long, Integer> availability(List<Long> offerIds) {
        Map<Long, Integer> out = new LinkedHashMap<>();
        if (offerIds == null || offerIds.isEmpty()) {
            return out;
        }
        offerIds.forEach(id -> out.put(id, 0));
        for (Map<String, Object> m : v.pool.countByOffer(List.copyOf(offerIds))) {
            Object status = get(m, "status");
            if ("AVAILABLE".equals(String.valueOf(status))) {
                out.put(((Number) get(m, "offerId")).longValue(), ((Number) get(m, "cnt")).intValue());
            }
        }
        return out;
    }

    private static Object get(Map<String, Object> m, String key) {
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    // ================================================================ 发放前取消

    /**
     * 未发放的虚拟子单取消（付款后取消、拒付败诉等，交易 / 售后走 interceptDelivery）：履约单未完成发放时置 REVOKED（停止重试）并整行成功；
     * 已发放的行失败（reason = ISSUED，须走虚拟商品退款）。
     */
    @Transactional
    InterceptResultView intercept(FulfillmentOrderRow fo, InterceptCommand cmd) {
        boolean issued = fo.fulfilledAt != null;
        if (!issued && !FulfillmentOrderStatus.REVOKED.name().equals(fo.status)) {
            LocalDateTime now = v.s.nowLdt();
            v.s.orders.update(
                    null,
                    new UpdateWrapper<FulfillmentOrderRow>()
                            .eq("id", fo.id)
                            .isNull("fulfilled_at")
                            .set("status", FulfillmentOrderStatus.REVOKED.name())
                            .set("next_retry_at", null)
                            .set("version", fo.version + 1)
                            .set("updated_at", now));
        }
        List<InterceptLineResult> lines = new ArrayList<>();
        for (InterceptLine l : cmd.lines()) {
            lines.add(new InterceptLineResult(
                    l.itemId(),
                    l.quantity(),
                    issued ? Quantity.ZERO : l.quantity(),
                    !issued,
                    issued ? "ISSUED" : null));
        }
        return new InterceptResultView(false, lines, List.of());
    }

    static Instant at(LocalDateTime t) {
        return FulfillmentStore.instant(t);
    }
}
