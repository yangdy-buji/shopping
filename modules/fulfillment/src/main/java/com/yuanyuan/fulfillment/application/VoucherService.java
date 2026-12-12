package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SignedTokens;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.VoucherRedeemed;
import com.yuanyuan.events.fulfillment.VoucherRedemptionReversed;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.RedeemToken;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.RedemptionView;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.StoreView;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.VoucherDetailView;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.VoucherView;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.LookupVoucherQuery;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.RedeemCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.RedemptionQuery;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.RedemptionRowView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.VoucherLookupView;
import com.yuanyuan.fulfillment.domain.VoucherState;
import com.yuanyuan.fulfillment.infrastructure.VoucherRedemptionRow;
import com.yuanyuan.fulfillment.infrastructure.VoucherRow;
import com.yuanyuan.merchant.api.MerchantApi;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/**
 * 服务券：买家券包、动态核销码，核销台查券、核销与撤销（专题“虚拟商品与租赁”“二维码与发放”“核销流程”；迭代 5 切片 5A，变更 iteration-5 #5、#7、#8）。
 */
@Component
class VoucherService {

    static final String TOKEN_PURPOSE = "voucher-redeem";
    static final int REFRESH_SECONDS = 60;
    static final Set<String> ACTIVE = Set.of(VoucherState.UNUSED, VoucherState.PARTIALLY_USED);

    private final VirtualStore v;

    VoucherService(VirtualStore v) {
        this.v = v;
    }

    // ================================================================ 买家

    PageResult<VoucherView> myVouchers(long buyerId, String tab, PageQuery page) {
        PageQuery p = VirtualStore.orFirst(page);
        QueryWrapper<VoucherRow> q = new QueryWrapper<VoucherRow>().eq("buyer_id", buyerId);
        if ("ACTIVE".equalsIgnoreCase(tab)) {
            q.in("status", ACTIVE);
        } else if ("USED".equalsIgnoreCase(tab)) {
            q.eq("status", VoucherState.USED_UP);
        } else if ("CLOSED".equalsIgnoreCase(tab)) {
            q.in("status", VoucherState.REFUNDED, VoucherState.EXPIRED);
        }
        q.orderByDesc("created_at").orderByAsc("unit_seq");
        Instant now = v.s.now();
        return VirtualStore.page(v.vouchers, q, p).map(x -> view(x, now));
    }

    List<VoucherView> orderVouchers(long buyerId, String orderNo) {
        Instant now = v.s.now();
        return v.vouchersOf(orderNo).stream()
                .filter(x -> x.buyerId == buyerId)
                .map(x -> view(x, now))
                .toList();
    }

    VoucherDetailView detail(long buyerId, String voucherNo) {
        VoucherRow x = owned(buyerId, voucherNo);
        List<VoucherRedemptionRow> rs = v.redemptions.selectList(new QueryWrapper<VoucherRedemptionRow>()
                .eq("voucher_no", voucherNo)
                .orderByDesc("redeemed_at"));
        Set<Long> storeIds = new LinkedHashSet<>(scope(x).storeIds());
        rs.forEach(r -> storeIds.add(r.storeId));
        Map<Long, MerchantApi.StoreView> stores = stores(x, storeIds);
        List<StoreView> eligible = new ArrayList<>();
        for (MerchantApi.StoreView s : stores.values()) {
            if ("ACTIVE".equals(s.status())
                    && (scope(x).all() || scope(x).storeIds().contains(s.id()))) {
                eligible.add(new StoreView(s.id(), s.name(), s.displayAddress(), s.timezone()));
            }
        }
        List<RedemptionView> redemptions = rs.stream()
                .map(r -> new RedemptionView(
                        r.redemptionNo,
                        r.voucherNo,
                        r.storeId,
                        stores.containsKey(r.storeId) ? stores.get(r.storeId).name() : null,
                        r.uses,
                        FulfillmentStore.instant(r.redeemedAt),
                        FulfillmentStore.instant(r.reversedAt)))
                .toList();
        return new VoucherDetailView(view(x, v.s.now()), eligible, redemptions);
    }

    RedeemToken issueToken(long buyerId, String voucherNo) {
        VoucherRow x = owned(buyerId, voucherNo);
        Instant now = v.s.now();
        VoucherState st = VirtualStore.state(x);
        String block = st.redeemBlock(
                FulfillmentStore.instant(x.validFrom),
                FulfillmentStore.instant(x.validTo),
                now,
                true,
                1,
                x.maxUsesPerRedemption);
        if (block != null && !"storeNotEligible".equals(block)) {
            throw new BizException(
                    FulfillmentError.FUL_VOUCHER_NOT_REDEEMABLE,
                    MessageText.variant(FulfillmentError.FUL_VOUCHER_NOT_REDEEMABLE, block));
        }
        Instant exp = now.plus(v.tokenTtl());
        String token = SignedTokens.issue(v.hmacKey(), TOKEN_PURPOSE, x.voucherNo, exp);
        return new RedeemToken(x.voucherNo, token, exp, v.decrypt(x.backupCodeCipher), REFRESH_SECONDS);
    }

    private VoucherRow owned(long buyerId, String voucherNo) {
        VoucherRow x = v.voucher(voucherNo);
        if (x == null || x.buyerId != buyerId) {
            throw new BizException(FulfillmentError.FUL_VOUCHER_NOT_FOUND);
        }
        return x;
    }

    // ================================================================ 核销台

    VoucherLookupView lookup(LookupVoucherQuery q) {
        VoucherRow x = resolve(q);
        boolean storeOk = storeEligible(x, q.storeId());
        VoucherState st = VirtualStore.state(x);
        String block = st.redeemBlock(
                FulfillmentStore.instant(x.validFrom),
                FulfillmentStore.instant(x.validTo),
                v.s.now(),
                storeOk,
                1,
                x.maxUsesPerRedemption);
        return new VoucherLookupView(
                x.voucherNo,
                x.orderNo,
                x.title,
                VirtualStore.buyerMasked(x.buyerId),
                x.totalUses,
                x.usedUses,
                st.remaining(),
                Math.min(x.maxUsesPerRedemption, st.remaining()),
                FulfillmentStore.instant(x.validTo),
                storeOk,
                block == null,
                block);
    }

    /** 扫码令牌验签；或备用码 + 手机后 4 位（券在下单时没有手机号则只核对备用码）。券须属于该商家。 */
    private VoucherRow resolve(LookupVoucherQuery q) {
        VoucherRow x;
        if (q.redeemToken() != null && !q.redeemToken().isBlank()) {
            Optional<String> no = SignedTokens.verify(
                    v.hmacKey(), TOKEN_PURPOSE, q.redeemToken().trim(), v.s.now());
            x = no.map(v::voucher).orElse(null);
        } else {
            String code = q.backupCode() == null ? "" : q.backupCode().replaceAll("\\s", "");
            if (!code.matches("\\d{8}")) {
                throw invalidCode();
            }
            List<VoucherRow> found = v.vouchers.selectList(new QueryWrapper<VoucherRow>()
                    .eq("backup_code_hash", v.hmac("voucher-backup", code))
                    .eq("seller_id", q.sellerId())
                    .orderByDesc("id")
                    .last("LIMIT 2"));
            x = found.isEmpty() ? null : found.getFirst();
            if (x != null && x.phoneLast4Hash != null) {
                String last4 = q.phoneLast4() == null ? "" : q.phoneLast4().replaceAll("\\D", "");
                if (last4.length() != 4
                        || !Hashes.constantTimeEquals(x.phoneLast4Hash, v.hmac("voucher-phone", last4))) {
                    x = null;
                }
            }
        }
        if (x == null || x.sellerId != q.sellerId()) {
            throw invalidCode();
        }
        return x;
    }

    private static BizException invalidCode() {
        return new BizException(FulfillmentError.FUL_REDEEM_CODE_INVALID);
    }

    /**
     * 核销服务券（门店或商家操作，按 requestId 幂等，重放返回原核销记录）：校验券属于该商家、在有效期内、门店可用、次数足够，
     * 扣减次数并记核销记录，发 VoucherRedeemed（带剩余次数与是否首次核销）。同一 requestId 并发时回滚本次扣减并报冲突，由调用方重试。
     */
    @Transactional
    RedemptionView redeem(RedeemCommand cmd) {
        if (cmd.requestId() == null
                || cmd.requestId().isBlank()
                || cmd.requestId().length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.redeemRequestId"));
        }
        VoucherRedemptionRow prior = byRequest(cmd.sellerId(), cmd.requestId());
        if (prior != null) {
            return redemptionView(prior, null);
        }
        VoucherRow x = v.voucher(cmd.voucherNo());
        if (x == null || x.sellerId != cmd.sellerId()) {
            throw new BizException(FulfillmentError.FUL_VOUCHER_NOT_FOUND);
        }
        boolean storeOk = storeEligible(x, cmd.storeId());
        Instant now = v.s.now();
        VoucherState st = VirtualStore.state(x);
        String block = st.redeemBlock(
                FulfillmentStore.instant(x.validFrom),
                FulfillmentStore.instant(x.validTo),
                now,
                storeOk,
                cmd.uses(),
                x.maxUsesPerRedemption);
        if (block != null) {
            throw new BizException(
                    FulfillmentError.FUL_VOUCHER_NOT_REDEEMABLE,
                    MessageText.variant(FulfillmentError.FUL_VOUCHER_NOT_REDEEMABLE, block));
        }
        boolean first = x.usedUses == 0;
        st.redeem(cmd.uses());
        LocalDateTime at = FulfillmentStore.ldt(now);
        v.save(x, st, at);
        VoucherRedemptionRow r = new VoucherRedemptionRow();
        r.id = v.s.ids.nextId();
        r.redemptionNo = "RD" + r.id;
        r.voucherNo = x.voucherNo;
        r.orderNo = x.orderNo;
        r.sellerId = x.sellerId;
        r.uses = cmd.uses();
        r.storeId = cmd.storeId();
        r.operatorId = cmd.operatorId();
        r.deviceId = cmd.deviceId() == null ? null : FulfillmentStore.truncate(cmd.deviceId(), 64);
        r.requestId = cmd.requestId();
        r.redeemedAt = at;
        try {
            v.redemptions.insert(r);
        } catch (DuplicateKeyException e) {
            // 同一 requestId 并发：回滚本次扣减，由调用方重试拿到先到者的结果
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        v.s.publish(new VoucherRedeemed(
                DomainEvent.newEventId(),
                r.redemptionNo,
                now,
                x.voucherNo,
                x.orderNo,
                x.itemId,
                x.buyerId,
                x.sellerId,
                r.redemptionNo,
                r.uses,
                st.remaining(),
                r.storeId,
                first,
                x.offerId,
                x.productId,
                x.title,
                Money.of(x.payAmount.toPlainString(), SiteContext.currency()),
                v.s.bizCodeOf(x.orderNo)));
        return redemptionView(r, null);
    }

    @Transactional
    void reverse(long sellerId, String redemptionNo, long operatorId) {
        VoucherRedemptionRow r =
                v.redemptions.selectOne(new QueryWrapper<VoucherRedemptionRow>().eq("redemption_no", redemptionNo));
        if (r == null || r.sellerId != sellerId) {
            throw new BizException(FulfillmentError.FUL_REDEMPTION_NOT_FOUND);
        }
        Instant now = v.s.now();
        if (r.reversedAt != null
                || FulfillmentStore.instant(r.redeemedAt)
                        .plus(v.reverseWindow())
                        .isBefore(now)) {
            throw new BizException(FulfillmentError.FUL_REDEMPTION_REVERSE_DENIED);
        }
        LocalDateTime at = FulfillmentStore.ldt(now);
        int n = v.redemptions.update(
                null,
                new UpdateWrapper<VoucherRedemptionRow>()
                        .eq("id", r.id)
                        .isNull("reversed_at")
                        .set("reversed_at", at)
                        .set("reversed_by", operatorId));
        if (n == 0) {
            throw new BizException(FulfillmentError.FUL_REDEMPTION_REVERSE_DENIED);
        }
        VoucherRow x = v.requireVoucher(r.voucherNo);
        VoucherState st = VirtualStore.state(x);
        st.reverse(r.uses);
        v.save(x, st, at);
        // 同一行多张券：还有别的券核销过时评价资格不收回
        long lineRedeemed = v.vouchers.selectCount(new QueryWrapper<VoucherRow>()
                .eq("order_no", x.orderNo)
                .eq("item_id", x.itemId)
                .gt("used_uses", 0));
        v.s.publish(new VoucherRedemptionReversed(
                DomainEvent.newEventId(),
                r.redemptionNo,
                now,
                x.voucherNo,
                x.orderNo,
                r.redemptionNo,
                r.uses,
                operatorId,
                x.buyerId == null ? 0L : x.buyerId,
                st.remaining(),
                lineRedeemed == 0,
                x.itemId == null ? 0L : x.itemId,
                v.s.bizCodeOf(x.orderNo)));
    }

    PageResult<RedemptionRowView> list(RedemptionQuery q) {
        PageQuery p = VirtualStore.orFirst(q.page());
        QueryWrapper<VoucherRedemptionRow> w = new QueryWrapper<VoucherRedemptionRow>().eq("seller_id", q.sellerId());
        if (q.storeId() != null) {
            w.eq("store_id", q.storeId());
        }
        if (q.voucherNo() != null && !q.voucherNo().isBlank()) {
            w.eq("voucher_no", q.voucherNo().trim());
        }
        w.orderByDesc("redeemed_at");
        PageResult<VoucherRedemptionRow> page = VirtualStore.page(v.redemptions, w, p);
        Set<Long> storeIds = new LinkedHashSet<>();
        Set<String> voucherNos = new LinkedHashSet<>();
        page.items().forEach(r -> {
            storeIds.add(r.storeId);
            voucherNos.add(r.voucherNo);
        });
        Map<Long, String> names = new HashMap<>();
        v.merchants.getStores(List.copyOf(storeIds)).forEach(s -> names.put(s.id(), s.name()));
        Map<String, String> titles = new HashMap<>();
        if (!voucherNos.isEmpty()) {
            v.vouchers
                    .selectList(new QueryWrapper<VoucherRow>().in("voucher_no", voucherNos))
                    .forEach(x -> titles.put(x.voucherNo, x.title));
        }
        Instant now = v.s.now();
        List<RedemptionRowView> rows = page.items().stream()
                .map(r -> new RedemptionRowView(
                        r.redemptionNo,
                        r.voucherNo,
                        r.orderNo,
                        titles.get(r.voucherNo),
                        r.storeId,
                        names.get(r.storeId),
                        r.uses,
                        r.operatorId,
                        FulfillmentStore.instant(r.redeemedAt),
                        FulfillmentStore.instant(r.reversedAt),
                        r.reversedAt == null
                                && !FulfillmentStore.instant(r.redeemedAt)
                                        .plus(v.reverseWindow())
                                        .isBefore(now)))
                .toList();
        return new PageResult<>(rows, page.total(), p.page(), p.size());
    }

    // ================================================================ 共用

    private VoucherRedemptionRow byRequest(long sellerId, String requestId) {
        return v.redemptions.selectOne(new QueryWrapper<VoucherRedemptionRow>()
                .eq("seller_id", sellerId)
                .eq("request_id", requestId));
    }

    private RedemptionView redemptionView(VoucherRedemptionRow r, String storeName) {
        return new RedemptionView(
                r.redemptionNo,
                r.voucherNo,
                r.storeId,
                storeName,
                r.uses,
                FulfillmentStore.instant(r.redeemedAt),
                FulfillmentStore.instant(r.reversedAt));
    }

    private boolean storeEligible(VoucherRow x, long storeId) {
        Scope sc = scope(x);
        return (sc.all() || sc.storeIds().contains(storeId)) && v.merchants.canRedeemAt(x.sellerId, storeId);
    }

    private Map<Long, MerchantApi.StoreView> stores(VoucherRow x, Set<Long> ids) {
        List<MerchantApi.StoreView> list = scope(x).all()
                ? concat(v.merchants.listStores(x.sellerId, false), v.merchants.getStores(List.copyOf(ids)))
                : v.merchants.getStores(List.copyOf(ids));
        Map<Long, MerchantApi.StoreView> out = new java.util.LinkedHashMap<>();
        list.forEach(s -> out.put(s.id(), s));
        return out;
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        List<T> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    record Scope(boolean all, List<Long> storeIds) {}

    static Scope scope(VoucherRow x) {
        Map<String, Object> m =
                FulfillmentStore.JSON.readValue(x.storeScope, new TypeReference<Map<String, Object>>() {});
        List<Long> ids = new ArrayList<>();
        if (m.get("storeIds") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Number n) {
                    ids.add(n.longValue());
                }
            }
        }
        return new Scope(Boolean.TRUE.equals(m.get("all")), ids);
    }

    static VoucherView view(VoucherRow x, Instant now) {
        VoucherState st = VirtualStore.state(x);
        Instant from = FulfillmentStore.instant(x.validFrom);
        Instant to = FulfillmentStore.instant(x.validTo);
        boolean redeemable = st.redeemBlock(from, to, now, true, 1, x.maxUsesPerRedemption) == null;
        return new VoucherView(
                x.voucherNo,
                x.orderNo,
                x.itemId,
                x.offerId,
                x.title,
                x.totalUses,
                x.usedUses,
                st.remaining(),
                x.frozenUses,
                x.refundedUses,
                x.expiredUses,
                x.status,
                st.refunding(),
                redeemable,
                from,
                to,
                scope(x).all(),
                x.refundPolicy,
                FulfillmentStore.instant(x.createdAt));
    }
}
