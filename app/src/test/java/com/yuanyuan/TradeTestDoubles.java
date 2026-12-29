package com.yuanyuan;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PayOrderStatus;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 交易集成测试的可控替身（运费与预计送达、营销空实现与优惠码桩、税、支付）：TradeFlowIntegrationTest 以 @Primary 注册，合并后真实实现到位也照用替身
 * （行为确定）；PendingI2StubsTrade 在真实实现缺席时用它们让所有 @SpringBootTest 能启动（合并时删除的是后者，本文件保留）。行为可由测试调整（公开字段）。
 */
public final class TradeTestDoubles {

    private TradeTestDoubles() {}

    // ---------------------------------------------------------------- 履约（运费 / 预计送达）

    /** 运费：STANDARD $5.99 / EXPEDITED $14.99（每个“卖家 + 配送方 + 配送方式”一次）；blockedStates 中的州不可配送。 */
    public static class StubFulfillment implements FulfillmentApi {
        public volatile Money standard = Money.usd("5.99");
        public volatile Money expedited = Money.usd("14.99");
        public final Set<String> blockedStates = ConcurrentHashMap.newKeySet();
        public final java.util.Map<Long, Integer> extraDaysByWarehouse = new ConcurrentHashMap<>();
        public final List<FreightQuery> queries = new CopyOnWriteArrayList<>();

        @Override
        public List<FreightQuote> calculateFreight(List<FreightQuery> list) {
            List<FreightQuote> out = new ArrayList<>();
            for (FreightQuery q : list) {
                queries.add(q);
                boolean ok = q.shipToState() == null || !blockedStates.contains(q.shipToState());
                // 不可配送与真实履约同形：原因码 + 文案 key（iteration-4 #272、#293）
                out.add(
                        ok
                                ? new FreightQuote(
                                        q.queryKey(),
                                        q.sellerId(),
                                        true,
                                        "EXPEDITED".equals(q.serviceLevel()) ? expedited : standard,
                                        null)
                                : FreightQuote.undeliverable(
                                        q.queryKey(),
                                        q.sellerId(),
                                        UndeliverableReason.REGION_RESTRICTED,
                                        UndeliverableReason.REGION_RESTRICTED.text(q.shipToState())));
            }
            return out;
        }

        @Override
        public DeliveryEstimate estimateDelivery(EstimateDeliveryQuery q) {
            LocalDate today = q.orderTime().atZone(ZoneOffset.UTC).toLocalDate();
            int fast = "EXPEDITED".equals(q.serviceLevel()) ? 1 : 3;
            // 按仓追加的在途天数（测试控制“换仓后预计送达变化”，iteration-4 #330）
            int extra = q.warehouses() == null
                    ? 0
                    : q.warehouses().stream()
                            .mapToInt(w -> extraDaysByWarehouse.getOrDefault(w.warehouseId(), 0))
                            .max()
                            .orElse(0);
            return new DeliveryEstimate(
                    today.plusDays(1), today.plusDays(fast + 1 + extra), today.plusDays(fast + 3 + extra), true);
        }

        // 迭代 3：建履约单与改地址（原 PendingI3StubsSettleTrade.Fake，履约真实实现合并后并入，集成测试行为保持确定）
        public final List<FulfillCommand> fulfilled = new CopyOnWriteArrayList<>();
        public final List<UpdateReceiverCommand> receiverUpdates = new CopyOnWriteArrayList<>();
        public final Set<String> notModifiable = ConcurrentHashMap.newKeySet();
        public final java.util.Map<String, String> updateFailures = new ConcurrentHashMap<>();
        public final java.util.Map<String, List<DeliveryView>> deliveries = new ConcurrentHashMap<>();

        @Override
        public AddressCheckView verifyAddress(PostalAddressDto address) {
            return new AddressCheckView(true, address, false, false, null, List.of());
        }

        @Override
        public FulfillmentView fulfill(FulfillCommand cmd) {
            fulfilled.add(cmd);
            return new FulfillmentView(
                    "FF" + cmd.orderNo(),
                    cmd.orderNo(),
                    cmd.periodNo(),
                    cmd.fulfillmentType(),
                    "PENDING",
                    List.of("DO" + cmd.orderNo()));
        }

        @Override
        public List<DeliveryView> listDeliveries(String orderNo) {
            return deliveries.getOrDefault(orderNo, List.of());
        }

        @Override
        public List<PackageView> listPackages(String orderNo) {
            return List.of();
        }

        @Override
        public boolean checkAddressModifiable(String orderNo) {
            return !notModifiable.contains(orderNo);
        }

        @Override
        public UpdateReceiverResult updateReceiver(UpdateReceiverCommand cmd) {
            receiverUpdates.add(cmd);
            String fail = updateFailures.get(cmd.orderNo());
            return fail == null
                    ? new UpdateReceiverResult(true, null, List.of())
                    : new UpdateReceiverResult(false, fail, List.of());
        }

        public void reset() {
            fulfilled.clear();
            receiverUpdates.clear();
            notModifiable.clear();
            updateFailures.clear();
            deliveries.clear();
        }
    }

    // ---------------------------------------------------------------- 营销（空实现 + 优惠码桩）

    public static final class StubPromotion implements PromotionCalcApi {
        public final List<String> locked = new CopyOnWriteArrayList<>();
        /** 设置后对第一行送一件该 offer 的赠品（买赠，赠品原价 $5.00、平台出资），收货地不可配送时 quote 带回缺货。 */
        public volatile Long giftOfferId;
        /** false 时付款前按支付方式身份复核不通过（风控票据 BLOCK）。 */
        public volatile boolean identityAllowed = true;

        @Override
        public QuoteResult quote(QuoteRequest r) {
            PromoCodeOutcome code =
                    r.promoCode() == null ? null : new PromoCodeOutcome(r.promoCode(), false, "This code isn't valid.");
            List<GiftLine> giftLines = List.of();
            List<GiftGroup> giftGroups = List.of();
            Long gift = giftOfferId;
            if (gift != null && !r.lines().isEmpty()) {
                String trigger = r.lines().getFirst().lineKey();
                boolean available = r.unavailableGiftOfferIds() == null
                        || !r.unavailableGiftOfferIds().contains(gift);
                giftGroups = List.of(new GiftGroup(
                        9L,
                        "Free gift",
                        1,
                        1,
                        false,
                        List.of(trigger),
                        List.of(new GiftOptionView(
                                gift,
                                "Gift",
                                null,
                                Money.usd("5.00"),
                                com.yuanyuan.common.Quantity.ONE,
                                available,
                                null,
                                true)),
                        null));
                if (available) {
                    giftLines = List.of(new GiftLine(
                            "gift:9:" + gift,
                            9L,
                            gift,
                            com.yuanyuan.common.Quantity.ONE,
                            Money.usd("5.00"),
                            List.of(trigger),
                            com.yuanyuan.promotion.api.Bearer.PLATFORM));
                }
            }
            return new QuoteResult(
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    giftGroups,
                    giftLines,
                    null,
                    List.of(),
                    code,
                    Money.zero(),
                    "q-" + r.mode(),
                    "v0");
        }

        @Override
        public QuoteResult lock(LockCommand c) {
            locked.add(c.parentOrderNo());
            return quote(c.request());
        }

        @Override
        public void dropGift(String parentOrderNo, String giftLineKey) {}

        @Override
        public IdentityCheckResult checkIdentityOnPay(String parentOrderNo, String identityHash) {
            return identityAllowed
                    ? new IdentityCheckResult(true, null, List.of())
                    : new IdentityCheckResult(false, "PROMO_CLAIM_LIMIT_BY_PAYMENT", List.of(9L));
        }

        @Override
        public void markUsed(String parentOrderNo) {}

        @Override
        public void release(String parentOrderNo) {}

        @Override
        public UsageStatusView getUsage(String parentOrderNo) {
            return new UsageStatusView(parentOrderNo, locked.contains(parentOrderNo) ? "LOCKED" : "NONE", false);
        }

        @Override
        public PromotionCalcApi.GiftReturnRequirement checkGiftReturn(PromotionCalcApi.GiftReturnQuery query) {
            throw new UnsupportedOperationException("测试桩未实现：checkGiftReturn");
        }

        @Override
        public void onRefund(PromotionCalcApi.RefundNotice notice) {
            throw new UnsupportedOperationException("测试桩未实现：onRefund");
        }
    }

    // ---------------------------------------------------------------- 税

    /** 按州税率（默认 7.25%，含运费）逐行计算；estimated 为 true 时模拟引擎不可用降级；记录 quote 与 commit 调用。 */
    public static final class StubTax implements TaxProvider {
        public volatile BigDecimal rate = new BigDecimal("0.0725");
        public volatile boolean estimated;
        /** 非空时附带价内含税拆分（cn-#37 的落库测试）：价内税额 = 净额 × 税率 ÷ (1 + 税率)，运费同税率。 */
        public volatile BigDecimal inclusiveRate;

        public final AtomicLong quotes = new AtomicLong();
        public final List<String> committed = new CopyOnWriteArrayList<>();

        @Override
        public TaxQuote quote(TaxRequest request) {
            quotes.incrementAndGet();
            List<GroupTax> groups = new ArrayList<>();
            for (TaxGroup g : request.groups()) {
                Map<String, Money> byLine = new LinkedHashMap<>();
                for (TaxLine l : g.lines()) {
                    BigDecimal base = l.amount()
                            .amount()
                            .subtract(
                                    l.discount() == null
                                            ? BigDecimal.ZERO
                                            : l.discount().amount())
                            .max(BigDecimal.ZERO);
                    byLine.put(
                            l.lineRef(),
                            Money.usd(base.multiply(rateFor(request)).setScale(2, RoundingMode.HALF_UP)));
                }
                Money freightTax = Money.usd(
                        g.freightAmount().amount().multiply(rateFor(request)).setScale(2, RoundingMode.HALF_UP));
                BigDecimal inc = inclusiveRate;
                Inclusive inclusive = null;
                if (inc != null) {
                    Map<String, Money> incTax = new LinkedHashMap<>();
                    Map<String, BigDecimal> incRate = new LinkedHashMap<>();
                    for (TaxLine l : g.lines()) {
                        Money net =
                                l.discount() == null ? l.amount() : l.amount().minus(l.discount());
                        incTax.put(
                                l.lineRef(),
                                com.yuanyuan.common.config.InclusiveTaxRates.includedTax(
                                        net.isPositive() ? net : Money.usd("0"), inc));
                        incRate.put(l.lineRef(), inc);
                    }
                    inclusive = new Inclusive(
                            incTax,
                            incRate,
                            com.yuanyuan.common.config.InclusiveTaxRates.includedTax(g.freightAmount(), inc),
                            inc);
                }
                groups.add(new GroupTax(
                        g.groupKey(),
                        estimated ? null : "taxcalc_" + g.groupKey() + "_" + quotes.get(),
                        byLine,
                        freightTax,
                        Map.of(),
                        estimated,
                        Instant.now().plusSeconds(86400),
                        inclusive));
            }
            return new TaxQuote(groups, estimated, estimated ? "FALLBACK" : "STUB");
        }

        BigDecimal rateFor(TaxRequest request) {
            String state = request.shipTo() == null ? null : request.shipTo().state();
            return state == null ? rate : stateRates.getOrDefault(state, rate);
        }

        @Override
        public void commit(String calculationId, String orderNo) {
            committed.add(calculationId + "@" + orderNo);
        }

        /** 按收货州覆盖税率（迭代 3 改地址试算）。 */
        public final Map<String, BigDecimal> stateRates = new ConcurrentHashMap<>();

        public final List<String> adjusted = new CopyOnWriteArrayList<>();
        public final List<String> reversed = new CopyOnWriteArrayList<>();

        @Override
        public void reverse(String orderNo, String refundNo, List<TaxReverseLine> lines) {
            reversed.add(refundNo + "@" + orderNo);
        }

        @Override
        public TaxQuote adjust(String orderNo, String changeNo, TaxRequest newRequest) {
            adjusted.add(changeNo + "@" + orderNo);
            return quote(newRequest);
        }
    }

    // ---------------------------------------------------------------- 支付

    /**
     * 支付替身：确认令牌 tok_success → SUCCEEDED，tok_3ds → 需要 3DS（PROCESSING + CLIENT_SECRET），tok_decline → FAILED。
     * 支付成功事件 PaySucceeded 由测试按需发布（真实实现由 webhook 驱动）。tryClose 返回 closeOutcome（默认 CLOSABLE）。验签 payableToken 与 riskTicket。
     */
    public static final class StubPayment implements PaymentApi {
        @Override
        public boolean refundOnHold(String payNo) {
            return false;
        }

        private final PayTokenSigner signer;
        public volatile CloseOutcome closeOutcome = CloseOutcome.CLOSABLE;
        public final Map<String, PayOrderView> orders = new ConcurrentHashMap<>();
        public final Map<String, PayableToken> tokens = new ConcurrentHashMap<>();
        public final List<String> closed = new CopyOnWriteArrayList<>();
        private final AtomicLong seq = new AtomicLong();

        public StubPayment(PayTokenSigner signer) {
            this.signer = signer;
        }

        @Override
        public List<PaymentOptionView> paymentOptions(long userId, Money amount, boolean marketplace) {
            return List.of();
        }

        @Override
        public PaymentStartView startPayment(StartPaymentCommand cmd, List<SellerShare> shares) {
            return startPayment(cmd);
        }

        @Override
        public PaymentStartView startPayment(StartPaymentCommand cmd) {
            if (!signer.verify(cmd.payableToken())) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "bad payable token");
            }
            if (!cmd.payableToken().payDeadline().isAfter(Instant.now())) {
                throw new BizException(CommonError.COMMON_CONFLICT, "deadline exceeded");
            }
            String parent = cmd.payableToken().parentOrderNo();
            tokens.put(parent, cmd.payableToken());
            String payNo = "PAY" + parent;
            String txnNo = "TXN" + seq.incrementAndGet();
            orders.put(
                    parent,
                    new PayOrderView(
                            payNo,
                            parent,
                            PayOrderStatus.WAIT_PAY,
                            cmd.payableToken().amount(),
                            Money.zero(),
                            Money.zero(),
                            null,
                            null,
                            cmd.payableToken().payDeadline(),
                            List.of()));
            return new PaymentStartView(
                    payNo,
                    txnNo,
                    "STRIPE",
                    cmd.payableToken().amount(),
                    cmd.payableToken().payDeadline(),
                    true,
                    new FrontAction("CLIENT_SECRET", "pi_secret"),
                    List.of());
        }

        @Override
        public PaymentMethodPreviewView preparePaymentMethod(PreparePaymentMethodCommand cmd) {
            return new PaymentMethodPreviewView(
                    cmd.txnNo(), "card_fp_" + cmd.confirmationToken(), "visa", "4242", false);
        }

        @Override
        public PaymentConfirmView confirmPayment(ConfirmPaymentCommand cmd) {
            if (!signer.verify(cmd.riskTicket())
                    || !cmd.txnNo().equals(cmd.riskTicket().txnNo())) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "bad risk ticket");
            }
            String parent = cmd.riskTicket().parentOrderNo();
            if ("BLOCK".equals(cmd.riskTicket().decision())) {
                record(parent, cmd.txnNo(), TxnStatus.FAILED, FailReason.RISK_BLOCKED);
                return new PaymentConfirmView(
                        cmd.payNo(), cmd.txnNo(), TxnStatus.FAILED, null, FailReason.RISK_BLOCKED, "Payment declined.");
            }
            return switch (cmd.confirmationToken()) {
                case "tok_3ds" -> {
                    record(parent, cmd.txnNo(), TxnStatus.PROCESSING, null);
                    yield new PaymentConfirmView(
                            cmd.payNo(),
                            cmd.txnNo(),
                            TxnStatus.PROCESSING,
                            new FrontAction("CLIENT_SECRET", "pi_3ds_secret"),
                            null,
                            null);
                }
                case "tok_decline" -> {
                    record(parent, cmd.txnNo(), TxnStatus.FAILED, FailReason.CARD_DECLINED);
                    yield new PaymentConfirmView(
                            cmd.payNo(),
                            cmd.txnNo(),
                            TxnStatus.FAILED,
                            null,
                            FailReason.CARD_DECLINED,
                            "Your card was declined.");
                }
                default -> {
                    record(parent, cmd.txnNo(), TxnStatus.SUCCEEDED, null);
                    yield new PaymentConfirmView(cmd.payNo(), cmd.txnNo(), TxnStatus.SUCCEEDED, null, null, null);
                }
            };
        }

        private void record(String parent, String txnNo, TxnStatus status, FailReason reason) {
            PayOrderView o = orders.get(parent);
            if (o == null) {
                return;
            }
            List<TxnView> txns = new ArrayList<>(o.transactions());
            txns.add(new TxnView(
                    txnNo,
                    "STRIPE",
                    com.yuanyuan.payment.api.PaymentMethodType.CARD,
                    status,
                    "visa",
                    "4242",
                    Money.zero(),
                    reason,
                    Instant.now()));
            orders.put(
                    parent,
                    new PayOrderView(
                            o.payNo(),
                            parent,
                            status == TxnStatus.SUCCEEDED ? PayOrderStatus.PAID : o.status(),
                            o.amount(),
                            status == TxnStatus.SUCCEEDED ? o.amount() : o.paidAmount(),
                            o.refundedAmount(),
                            status == TxnStatus.SUCCEEDED ? txnNo : null,
                            status == TxnStatus.SUCCEEDED ? Instant.now() : null,
                            o.expireAt(),
                            txns));
        }

        @Override
        public PayOrderView queryByParentOrder(String parentOrderNo) {
            PayOrderView v = orders.get(parentOrderNo);
            if (v == null) {
                throw new BizException(CommonError.COMMON_NOT_FOUND);
            }
            return v;
        }

        @Override
        public CloseOutcome tryClose(String parentOrderNo, String reason) {
            if (closeOutcome == CloseOutcome.CLOSABLE) {
                closed.add(parentOrderNo);
            }
            return closeOutcome;
        }

        /** 记录退款请求（迭代 3 改地址差额）；按 (bizType, bizNo) 幂等，退款结果由测试发布 RefundSucceeded。 */
        public final Map<String, RefundRequestCommand> refunds = new ConcurrentHashMap<>();

        @Override
        public RefundView refund(RefundRequestCommand cmd) {
            refunds.putIfAbsent(cmd.bizType() + ":" + cmd.bizNo(), cmd);
            return new RefundView(
                    "RF" + cmd.bizNo(),
                    cmd.bizType(),
                    cmd.bizNo(),
                    cmd.txnNo(),
                    cmd.amount(),
                    com.yuanyuan.payment.api.RefundMethod.ONLINE,
                    com.yuanyuan.payment.api.RefundStatus.PROCESSING,
                    1,
                    null);
        }

        @Override
        public RefundView queryRefund(String refundNo) {
            throw new UnsupportedOperationException("queryRefund is not stubbed");
        }

        @Override
        public PaymentApi.RefundView retryRefund(String refundNo, long operatorId) {
            throw new UnsupportedOperationException("测试桩未实现：retryRefund");
        }

        @Override
        public PaymentApi.WalletOrderStartView createWalletOrder(PaymentApi.CreateWalletOrderCommand cmd) {
            throw new UnsupportedOperationException("测试桩未实现：createWalletOrder");
        }

        @Override
        public PaymentApi.PaymentStartView settleWithoutCharge(PaymentApi.SettleZeroCommand cmd) {
            throw new UnsupportedOperationException("测试桩未实现：settleWithoutCharge");
        }
    }
}
