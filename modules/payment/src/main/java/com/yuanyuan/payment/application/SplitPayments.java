package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SellerTransferResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SplitItem;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SplitKey;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.api.PaymentApi.SellerShare;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.SellerPayoutApi.OrderShare;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.domain.SplitAllocation;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PaySplitMapper;
import com.yuanyuan.payment.infrastructure.PaySplitMapper.PaySplitRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import com.yuanyuan.payment.infrastructure.SellerPayoutMapper;
import com.yuanyuan.payment.infrastructure.SellerPayoutRows.AccountRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 合单支付的子单（多商家中国站，iteration-5 #1071）：买家付的钱冻结在各商家的渠道账户里，按结算单分走平台应得的部分再解冻；退款按子单退。
 *
 * <ul>
 *   <li>分账与退款互斥：有退款在途的子单不分账，分账中的子单退款先等
 *   <li>分账金额一次算好落库再发，之后重发都用同一组数
 *   <li>分账后的退款从商家余额出：先把平台分走的按比例退回，商家自己承担的部分记成结算单撤回，抵他以后的退款扣减
 * </ul>
 */
@Component
class SplitPayments {

    private static final Logger log = LoggerFactory.getLogger(SplitPayments.class);

    static final String HELD = "HELD";
    static final String SETTLING = "SETTLING";
    static final String SETTLED = "SETTLED";

    /** 渠道 180 天后自动解冻，提前一个月告警。 */
    static final Duration HELD_ALERT = Duration.ofDays(150);

    private final PaySplitMapper splits;
    private final PayTransactionMapper txns;
    private final SellerPayoutMapper accounts;
    private final ChannelPaymentApi channels;
    private final PaySupport s;
    private final BigDecimal maxPlatformRate;

    SplitPayments(
            PaySplitMapper splits,
            PayTransactionMapper txns,
            SellerPayoutMapper accounts,
            ChannelPaymentApi channels,
            PaySupport s,
            @Value("${shop.payment.split.max-platform-rate:0.30}") BigDecimal maxPlatformRate) {
        this.splits = splits;
        this.txns = txns;
        this.accounts = accounts;
        this.channels = channels;
        this.s = s;
        this.maxPlatformRate = maxPlatformRate;
    }

    boolean supported(String provider) {
        return channels.supportsSplitPayment(provider);
    }

    // ---- 付款 ----

    /** 每个商家都有可收款的账户才能付款；在建支付尝试之前检查。 */
    void requireAccounts(String provider, List<SellerShare> shares) {
        shares.forEach(x -> activeAccount(provider, x.sellerId()));
    }

    /** 给一次支付尝试建子单；应付为 0 的订单没有钱可收，不建。 */
    List<SplitItem> open(PayTransactionRow t, List<SellerShare> shares) {
        BigDecimal total = shares.stream().map(x -> x.amount().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(t.amount) != 0) {
            throw new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        List<PaySplitRow> rows = new ArrayList<>();
        for (SellerShare x : shares) {
            if (x.amount().isPositive()) {
                rows.add(row(t, x, rows.size() + 1));
            }
        }
        s.tx(st -> {
            rows.forEach(splits::insert);
            return null;
        });
        return rows.stream()
                .map(r -> new SplitItem(
                        r.splitNo, r.channelAccountId, money(r.amount, r.currency), money(r.subsidy, r.currency)))
                .toList();
    }

    private PaySplitRow row(PayTransactionRow t, SellerShare x, int seq) {
        PaySplitRow r = new PaySplitRow();
        r.splitNo = "%s_%02d".formatted(t.txnNo, seq);
        r.txnNo = t.txnNo;
        r.orderNo = x.orderNo();
        r.sellerId = x.sellerId();
        r.provider = t.provider;
        r.channelAccountId = activeAccount(t.provider, x.sellerId()).channelAccountId;
        r.amount = x.amount().amount();
        r.subsidy = x.platformSubsidy().amount();
        r.currency = t.currency;
        r.createdAt = s.nowUtc();
        return r;
    }

    private AccountRow activeAccount(String provider, long sellerId) {
        AccountRow a = accounts.account(sellerId);
        if (a == null || !"ACTIVE".equals(a.status) || !provider.equals(a.provider)) {
            log.error("seller {} has no active {} account, the buyer cannot pay", sellerId, provider);
            throw new BizException(PaymentError.PAY_SELLER_ACCOUNT_NOT_READY);
        }
        return a;
    }

    // ---- 退款 ----

    /** 该支付是不是合单；是的话整笔退款要按子单逐笔退。 */
    List<PaySplitRow> ofTxn(String txnNo) {
        return splits.ofTxn(txnNo);
    }

    /**
     * 退款落到哪一笔子单，并锁住它核对可退余额；不是合单返回空。
     *
     * @param orderNo 交易子单号；合单只有一笔子单时可空
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String forRefund(String txnNo, String orderNo, Money amount) {
        List<PaySplitRow> all = splits.ofTxn(txnNo);
        if (all.isEmpty()) {
            return null;
        }
        PaySplitRow r = all.stream()
                .filter(x -> orderNo == null ? all.size() == 1 : orderNo.equals(x.orderNo))
                .findFirst()
                .orElseThrow(() -> new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED));
        PaySplitRow locked = splits.lock(r.splitNo);
        if (splits.refundReserved(r.splitNo).add(amount.amount()).compareTo(locked.amount) > 0) {
            throw new BizException(PaymentError.PAY_REFUND_EXCEEDED);
        }
        return r.splitNo;
    }

    /** 发退款前的准备结果：{@code waitFor} 非空表示还不能退，稍后再试。 */
    record RefundGate(SplitKey key, String waitFor) {}

    /** 分账中的先等；已分账的先把平台分走的按比例退回商家账户。渠道异常直接抛出。 */
    RefundGate beforeRefund(RefundOrderRow r) {
        PaySplitRow x = s.tx(st -> planGiveBack(r));
        SplitKey key = key(x);
        if (SETTLING.equals(x.status)) {
            return new RefundGate(key, "SPLIT_SETTLING");
        }
        if (r.giveBack == null || r.giveBack.signum() == 0 || Boolean.TRUE.equals(r.giveBackDone)) {
            return new RefundGate(key, null);
        }
        SellerTransferResult res = channels.giveBackSplit(key, x.splitNo, r.refundNo, money(r.giveBack, r.currency));
        if (!"DONE".equals(res.outcome())) {
            log.warn("give back for refund {} is {}: {}", r.refundNo, res.outcome(), res.code());
            return new RefundGate(key, "SPLIT_GIVE_BACK_" + res.outcome());
        }
        s.tx(st -> {
            if (splits.giveBackDone(r.refundNo, s.nowUtc()) > 0) {
                splits.addGivenBack(x.splitNo, r.giveBack, s.nowUtc());
            }
            return null;
        });
        return new RefundGate(key, null);
    }

    private PaySplitRow planGiveBack(RefundOrderRow r) {
        PaySplitRow x = splits.lock(r.splitNo);
        if (!SETTLED.equals(x.status) || r.giveBack != null) {
            return x;
        }
        BigDecimal left =
                x.platformAmount.subtract(x.givenBack).subtract(splits.giveBackPlanned(x.splitNo, r.refundNo));
        // 这次退款占剩余未退订单额的比例；退光时正好全部退回
        BigDecimal rest = x.amount.subtract(splits.refundReserved(x.splitNo)).add(r.amount);
        BigDecimal back = left.multiply(r.amount).divide(rest, 2, RoundingMode.DOWN);
        r.giveBack = back.min(left).min(r.amount).max(BigDecimal.ZERO);
        splits.planGiveBack(r.refundNo, r.giveBack, s.nowUtc());
        return x;
    }

    /** 退款成功（在退款的事务里）：累计已退；已分账的，商家自己承担的部分记成从原结算单撤回。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void refunded(RefundOrderRow r, PayOrderRow order) {
        PaySplitRow x = splits.lock(r.splitNo);
        if (splits.addRefunded(x.splitNo, r.amount, s.nowUtc()) == 0) {
            log.error("refund {} exceeds the split {}, check manually", r.refundNo, x.splitNo);
        }
        if (!SETTLED.equals(x.status) || x.billNo == null) {
            return;
        }
        BigDecimal bySeller = r.giveBack == null ? r.amount : r.amount.subtract(r.giveBack);
        if (bySeller.signum() > 0) {
            s.recordFlow(
                    SellerPayoutService.FLOW,
                    1,
                    money(bySeller, r.currency),
                    r.provider,
                    r.refundNo,
                    null,
                    r.payNo,
                    order.parentOrderNo,
                    r.refundNo,
                    "SELLER_BILL",
                    x.billNo,
                    order.bizCode);
        }
    }

    // ---- 分账 ----

    /** @param code 没完成的原因；{@code refused} 为真时一分钱都没动，可以退回重来 */
    record SettleResult(boolean done, boolean refused, String code) {
        static final SettleResult DONE = new SettleResult(true, false, null);

        static SettleResult refused(String code) {
            return new SettleResult(false, true, code);
        }

        static SettleResult pending(String code) {
            return new SettleResult(false, false, code);
        }
    }

    /** 按结算单分账；可反复调用，直到全部完成。 */
    SettleResult settle(long sellerId, String billNo, Money total, List<OrderShare> shares) {
        List<PaySplitRow> rows = splits.ofBill(billNo);
        if (rows.isEmpty()) {
            String refused = plan(sellerId, billNo, total, shares);
            if (refused != null) {
                return SettleResult.refused(refused);
            }
            rows = splits.ofBill(billNo);
        }
        String pending = null;
        for (PaySplitRow r : rows) {
            if (SETTLED.equals(r.status)) {
                continue;
            }
            String code;
            try {
                code = settleOne(r);
            } catch (BizException e) {
                code = e.code();
            }
            if (code != null) {
                log.warn("split {} of bill {} not settled yet: {}", r.splitNo, billNo, code);
                pending = code;
            }
        }
        return pending == null ? SettleResult.DONE : SettleResult.pending(pending);
    }

    private record Planned(PaySplitRow row, BigDecimal subsidy, BigDecimal distributable) {}

    /** 算好每笔子单平台分走多少并一次落库；任何一笔不满足就整单不动。 */
    private String plan(long sellerId, String billNo, Money total, List<OrderShare> shares) {
        if (shares.isEmpty()) {
            return "NO_HELD_ORDER";
        }
        List<String> orderNos = shares.stream().map(OrderShare::orderNo).toList();
        var held = splits.held(sellerId, orderNos).stream().collect(Collectors.toMap(r -> r.orderNo, r -> r));
        List<Planned> planned = new ArrayList<>();
        List<SplitAllocation.Slot> slots = new ArrayList<>();
        for (OrderShare x : shares) {
            PaySplitRow r = held.get(x.orderNo());
            if (r == null) {
                if (x.amount().isZero()) {
                    continue;
                }
                return "ORDER_NOT_HELD";
            }
            BigDecimal left = r.amount.subtract(r.refunded);
            BigDecimal subsidy = r.subsidy.multiply(left).divide(r.amount, 2, RoundingMode.DOWN);
            BigDecimal distributable = left.signum() == 0
                    ? BigDecimal.ZERO
                    : channels.splitFrozen(key(r)).amount().add(subsidy);
            BigDecimal cap = left.multiply(maxPlatformRate).setScale(2, RoundingMode.DOWN);
            planned.add(new Planned(r, subsidy, distributable));
            slots.add(new SplitAllocation.Slot(
                    x.amount().amount(), distributable.subtract(cap).max(BigDecimal.ZERO), distributable));
        }
        List<BigDecimal> toSeller =
                SplitAllocation.allocate(total.amount(), slots).orElse(null);
        if (toSeller == null) {
            return "SPLIT_OUT_OF_RANGE";
        }
        return s.tx(st -> {
            for (int i = 0; i < planned.size(); i++) {
                Planned p = planned.get(i);
                splits.lock(p.row().splitNo);
                if (splits.refundsInProgress(p.row().splitNo) > 0
                        || splits.startSettle(
                                        p.row().splitNo,
                                        billNo,
                                        p.subsidy(),
                                        p.distributable().subtract(toSeller.get(i)),
                                        p.row().refunded,
                                        s.nowUtc())
                                == 0) {
                    st.setRollbackOnly();
                    return "REFUND_IN_PROGRESS";
                }
            }
            return null;
        });
    }

    /** @return 没完成的原因，完成为空 */
    private String settleOne(PaySplitRow r) {
        if (r.refunded.compareTo(r.amount) < 0) {
            SplitKey key = key(r);
            if (r.subsidyPaid.signum() > 0 && !Boolean.TRUE.equals(r.subsidized)) {
                SellerTransferResult x = channels.subsidizeSplit(key, r.splitNo, money(r.subsidyPaid, r.currency));
                if (!"DONE".equals(x.outcome())) {
                    return code(x);
                }
                splits.subsidized(r.splitNo, s.nowUtc());
            }
            SellerTransferResult x = channels.settleSplit(key, r.splitNo, money(r.platformAmount, r.currency));
            if (!"DONE".equals(x.outcome())) {
                return code(x);
            }
        }
        splits.settled(r.splitNo, s.nowUtc());
        return null;
    }

    private static String code(SellerTransferResult x) {
        return x.code() == null ? x.outcome() : x.code();
    }

    /** 每天看一次：快到渠道自动解冻期限的子单告警。 */
    void alertLongHeld() {
        List<String> old = splits.heldBefore(s.nowUtc().minus(HELD_ALERT));
        if (!old.isEmpty()) {
            log.error(
                    "{} split payments held for over {} days, settle them before the channel releases the money: {}",
                    old.size(),
                    HELD_ALERT.toDays(),
                    old);
        }
    }

    // ---- 工具 ----

    private SplitKey key(PaySplitRow r) {
        PayTransactionRow t = txns.findByTxnNo(r.txnNo);
        return new SplitKey(r.provider, t.channelPaymentId, r.splitNo, r.channelAccountId);
    }

    private static Money money(BigDecimal v, String currency) {
        return PaymentMappings.money(v, currency);
    }
}
