package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SellerAccountView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SellerTransferResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.SellerApplymentApi;
import com.yuanyuan.payment.api.SellerPayoutApi;
import com.yuanyuan.payment.infrastructure.SellerPayoutMapper;
import com.yuanyuan.payment.infrastructure.SellerPayoutRows.AccountRow;
import com.yuanyuan.payment.infrastructure.SellerPayoutRows.TransferRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 商家收款账户与转账（iteration-5 #1068）。渠道调用都在事务外；转账先落库占住再发，成功时在同一事务里记资金流水。 */
@Service
class SellerPayoutService implements SellerPayoutApi {

    private static final Logger log = LoggerFactory.getLogger(SellerPayoutService.class);

    static final String TRANSFER = "TRANSFER";
    static final String REVERSAL = "REVERSAL";
    static final String FLOW = "SELLER_TRANSFER";

    /** 发送中的租约，长于渠道写超时。 */
    private static final Duration LEASE = Duration.ofMinutes(2);
    /** 一张结算单可能有上百笔订单要逐笔分账。 */
    private static final Duration SPLIT_LEASE = Duration.ofMinutes(20);

    private final SellerPayoutMapper mapper;
    private final ChannelPaymentApi channels;
    private final PaySupport s;
    private final IdGenerator ids;
    private final String provider;
    private final SplitPayments splits;
    private final SellerApplymentService applyments;

    SellerPayoutService(
            SellerPayoutMapper mapper,
            ChannelPaymentApi channels,
            PaySupport s,
            IdGenerator ids,
            SplitPayments splits,
            SellerApplymentService applyments,
            @Value("${shop.seller.payout-provider:}") String provider) {
        this.mapper = mapper;
        this.channels = channels;
        this.s = s;
        this.ids = ids;
        this.provider = provider;
        this.splits = splits;
        this.applyments = applyments;
    }

    @Override
    public boolean available() {
        return !provider.isBlank()
                && (channels.supportsSellerPayout(provider) || channels.supportsSplitPayment(provider));
    }

    // ---- 账户 ----

    @Override
    public Optional<SellerPayoutAccount> account(long sellerId) {
        return Optional.ofNullable(mapper.account(sellerId))
                .map(SellerPayoutService::view)
                .or(() -> applyments.applyment(sellerId).map(a -> applying(sellerId, a)));
    }

    @Override
    public Optional<SellerPayoutAccount> refreshAccount(long sellerId) {
        AccountRow a = mapper.account(sellerId);
        if (a == null || !channels.supportsSellerPayout(a.provider)) {
            applyments.refreshApplyment(sellerId); // 平台代交资料的渠道，状态跟着申请走
            return account(sellerId);
        }
        save(sellerId, a.provider, channels.querySellerAccount(a.provider, a.channelAccountId));
        return account(sellerId);
    }

    @Override
    public String startOnboarding(SellerOnboardingRequest r) {
        if (provider.isBlank() || !channels.supportsSellerPayout(provider)) {
            throw new BizException(PaymentError.PAY_SELLER_PAYOUT_UNAVAILABLE);
        }
        AccountRow a = mapper.account(r.sellerId());
        if (a == null) {
            save(
                    r.sellerId(),
                    provider,
                    channels.createSellerAccount(new ChannelPaymentApi.SellerAccountCommand(
                            provider, String.valueOf(r.sellerId()), r.email(), r.displayName(), r.country())));
            a = mapper.account(r.sellerId());
        }
        return channels.sellerOnboardingLink(a.provider, a.channelAccountId, r.returnUrl(), r.refreshUrl());
    }

    /** 申请还没开通：账户号为空，不能收款。 */
    private static SellerPayoutAccount applying(long sellerId, SellerApplymentApi.SellerApplymentView a) {
        String status = switch (a.status()) {
            case "REVIEWING", "DISABLED" -> a.status();
            default -> "ONBOARDING";
        };
        return new SellerPayoutAccount(sellerId, a.provider(), "", status, a.notes(), a.checkedAt());
    }

    private void save(long sellerId, String provider, SellerAccountView v) {
        AccountRow a = new AccountRow();
        a.sellerId = sellerId;
        a.provider = provider;
        a.channelAccountId = v.channelAccountId();
        a.status = v.status();
        String missing = String.join(",", v.requirements());
        a.requirements = missing.substring(0, Math.min(1000, missing.length()));
        a.checkedAt = s.nowUtc();
        mapper.saveAccount(a);
    }

    // ---- 转账与撤回 ----

    @Override
    public SellerTransferView transfer(
            long sellerId, String billNo, Money amount, List<OrderShare> orders, long operatorId) {
        TransferRow t = mapper.transfer(TRANSFER, billNo);
        if (t == null) {
            requirePositive(amount);
            AccountRow a = mapper.account(sellerId);
            if (a == null || !"ACTIVE".equals(a.status)) {
                throw new BizException(PaymentError.PAY_SELLER_ACCOUNT_NOT_READY);
            }
            TransferRow row = row(TRANSFER, billNo, billNo, sellerId, amount, operatorId);
            row.provider = a.provider;
            row.channelAccountId = a.channelAccountId;
            mapper.insertTransfer(row);
            t = mapper.transfer(TRANSFER, billNo);
        }
        requireSame(t, sellerId, amount);
        return channels.supportsSplitPayment(t.provider) ? split(t, orders) : send(t);
    }

    @Override
    public SellerTransferView reverse(String billNo, String requestNo, Money amount, long operatorId) {
        requirePositive(amount);
        TransferRow t = s.tx(st -> {
            TransferRow source = mapper.lockTransfer(billNo);
            if (source == null || !"DONE".equals(source.status)) {
                throw new BizException(PaymentError.PAY_SELLER_TRANSFER_NOT_FOUND);
            }
            BigDecimal left = source.amount.subtract(mapper.reversed(billNo, requestNo));
            if (!source.currency.equals(amount.currency().getCurrencyCode())
                    || amount.amount().compareTo(left) > 0) {
                throw new BizException(PaymentError.PAY_SELLER_REVERSAL_EXCEEDS);
            }
            if (channels.supportsSplitPayment(source.provider)) {
                throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
            }
            TransferRow row = row(REVERSAL, requestNo, billNo, source.sellerId, amount, operatorId);
            row.provider = source.provider;
            row.channelAccountId = source.channelAccountId;
            row.sourceChannelId = source.channelId;
            mapper.insertTransfer(row);
            return mapper.transfer(REVERSAL, requestNo);
        });
        requireSame(t, t.sellerId, amount);
        return send(t);
    }

    /** 合单分账：把这些订单冻结的货款分账并解冻，全部完成才算转账成功。 */
    private SellerTransferView split(TransferRow t, List<OrderShare> orders) {
        LocalDateTime now = s.nowUtc();
        if (mapper.claim(t.id, now.plus(SPLIT_LEASE), now) == 0) {
            return current(t);
        }
        SplitPayments.SettleResult r;
        try {
            r = splits.settle(t.sellerId, t.bizNo, money(t), orders);
        } catch (BizException e) {
            r = SplitPayments.SettleResult.pending(e.code());
        }
        if (r.done()) {
            done(t, t.transferNo);
        } else if (r.refused()) {
            log.warn("split settlement of {} refused: {}", t.bizNo, r.code());
            mapper.failed(t.id, r.code(), s.nowUtc());
        } else {
            mapper.stillPending(t.id, r.code(), s.nowUtc());
        }
        return current(t);
    }

    private SellerTransferView send(TransferRow t) {
        LocalDateTime now = s.nowUtc();
        if (mapper.claim(t.id, now.plus(LEASE), now) == 0) {
            return current(t); // 已完成，或另一处正在发
        }
        Money amount = money(t);
        boolean resend = t.sends > 0;
        SellerTransferResult r;
        try {
            r = TRANSFER.equals(t.kind)
                    ? channels.transferToSeller(new ChannelPaymentApi.SellerTransferCommand(
                            t.provider, t.transferNo, t.attempt, resend, t.channelAccountId, amount))
                    : channels.reverseSellerTransfer(new ChannelPaymentApi.SellerReversalCommand(
                            t.provider, t.transferNo, t.attempt, resend, t.sourceChannelId, amount));
        } catch (BizException e) {
            // 结果未知或渠道暂不可用：保持处理中，下次用同一次数重发
            log.warn("seller {} {} not confirmed: {}", t.kind, t.transferNo, e.getMessage());
            mapper.release(t.id, s.nowUtc());
            return current(t);
        }
        if ("DONE".equals(r.outcome())) {
            done(t, r.channelId());
        } else {
            String code = "INSUFFICIENT_BALANCE".equals(r.outcome()) ? r.outcome() : r.code();
            log.warn("seller {} {} refused by {}: {}", t.kind, t.transferNo, t.provider, r.code());
            mapper.failed(t.id, code == null ? "REJECTED" : code.substring(0, Math.min(64, code.length())), s.nowUtc());
        }
        return current(t);
    }

    /** 记成功并在同一事务里写资金流水。 */
    private void done(TransferRow t, String channelId) {
        s.tx(st -> {
            if (mapper.done(t.id, channelId, s.nowUtc()) > 0) {
                s.recordFlow(
                        FLOW,
                        TRANSFER.equals(t.kind) ? -1 : 1,
                        money(t),
                        t.provider,
                        channelId,
                        null,
                        null,
                        null,
                        t.transferNo,
                        "SELLER_BILL",
                        t.bizNo,
                        "");
            }
            return null;
        });
    }

    /** 定时任务：重发结果未知的撤回（转账由结算按结算单重发）。 */
    void retryReversals() {
        for (TransferRow t : mapper.pendingReversals(s.nowUtc().minusMinutes(5))) {
            send(t);
        }
    }

    @Override
    public List<SellerTransferView> transfers(long sellerId, int limit) {
        return mapper.transfers(sellerId, Math.clamp(limit, 1, 200)).stream()
                .map(SellerPayoutService::view)
                .toList();
    }

    // ---- 工具 ----

    private TransferRow row(String kind, String requestNo, String billNo, long sellerId, Money amount, long operator) {
        TransferRow t = new TransferRow();
        t.id = ids.nextId();
        t.transferNo = (TRANSFER.equals(kind) ? "ST" : "SR") + t.id;
        t.kind = kind;
        t.requestNo = requestNo;
        t.bizNo = billNo;
        t.sellerId = sellerId;
        t.amount = amount.amount();
        t.currency = amount.currency().getCurrencyCode();
        t.createdBy = operator;
        t.createdAt = s.nowUtc();
        return t;
    }

    private static void requirePositive(Money amount) {
        if (amount == null || amount.amount().signum() <= 0) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    /** 同一幂等号不能换商家或金额。 */
    private static void requireSame(TransferRow t, long sellerId, Money amount) {
        if (t.sellerId != sellerId
                || t.amount.compareTo(amount.amount()) != 0
                || !t.currency.equals(amount.currency().getCurrencyCode())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private SellerTransferView current(TransferRow t) {
        return view(mapper.transfer(t.kind, t.requestNo));
    }

    private static Money money(TransferRow t) {
        return Money.of(t.amount, Currency.getInstance(t.currency));
    }

    private static SellerPayoutAccount view(AccountRow a) {
        return new SellerPayoutAccount(
                a.sellerId,
                a.provider,
                a.channelAccountId,
                a.status,
                a.requirements.isEmpty() ? List.of() : List.of(a.requirements.split(",")),
                instant(a.checkedAt));
    }

    private static SellerTransferView view(TransferRow t) {
        return new SellerTransferView(
                t.transferNo,
                t.kind,
                t.bizNo,
                t.sellerId,
                money(t),
                t.status,
                t.channelId,
                t.failCode,
                instant(t.createdAt),
                instant(t.finishedAt));
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
