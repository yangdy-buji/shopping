package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.payment.api.SellerPayoutApi;
import com.yuanyuan.payment.api.SellerPayoutApi.SellerTransferView;
import com.yuanyuan.settlement.api.SellerBillPayoutApi;
import com.yuanyuan.settlement.api.SellerSettlementApi.BillView;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper.BillRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 结算单经渠道转账（iteration-5 #1068）。先把单改成 PAYING（此后不能作废或登记线下付款）再调渠道；转账成功后的入账与改为已付款由
 * {@link SellerPayoutListener} 按资金流水完成，渠道明确拒绝时退回待付款。
 */
@Service
class SellerBillPayoutService implements SellerBillPayoutApi {

    static final String AUTO_KEY = "settlement.auto-payout";

    private static final Logger log = LoggerFactory.getLogger(SellerBillPayoutService.class);

    private final SellerBillMapper mapper;
    private final SellerBillService bills;
    private final SellerPayoutApi payouts;
    private final SysConfig config;
    private final Clock clock;

    SellerBillPayoutService(
            SellerBillMapper mapper, SellerBillService bills, SellerPayoutApi payouts, SysConfig config, Clock clock) {
        this.mapper = mapper;
        this.bills = bills;
        this.payouts = payouts;
        this.config = config;
        this.clock = clock;
    }

    @Override
    public BillView payBill(String billNo, long operatorId) {
        BillRow b = bills.requireBill(billNo);
        if (!"PAYING".equals(b.status)) {
            if (!payouts.account(b.sellerId)
                    .map(SellerPayoutApi.SellerPayoutAccount::active)
                    .orElse(false)) {
                throw new BizException(SettlementError.SETTLE_PAYOUT_ACCOUNT_NOT_READY);
            }
            if (mapper.heldOrders(billNo) > 0) {
                throw new BizException(SettlementError.SETTLE_BILL_ON_HOLD);
            }
            if (mapper.startPayout(billNo, operatorId, now()) == 0) {
                throw new BizException(SettlementError.SETTLE_BILL_STATE);
            }
        }
        Currency currency = Currency.getInstance(b.currency);
        List<SellerPayoutApi.OrderShare> orders = mapper.saleOrders(billNo).stream()
                .map(o -> new SellerPayoutApi.OrderShare(o.orderNo, Money.of(o.netAmount, currency)))
                .toList();
        SellerTransferView t =
                payouts.transfer(b.sellerId, billNo, Money.of(b.netAmount, currency), orders, operatorId);
        if ("FAILED".equals(t.status())) {
            mapper.payoutRefused(billNo, t.failCode(), now());
        } else if (t.failCode() != null) {
            mapper.payoutWaiting(billNo, t.failCode(), now()); // 分账没做完，下次接着做
        }
        return bills.bill(b.sellerId, billNo);
    }

    /** 核对转账中的单；打开自动转账后，也把可付的新单转出去。单张失败不影响其他单。 */
    void run() {
        if (!payouts.available()) {
            return;
        }
        for (String billNo : mapper.billNosByStatus("PAYING")) {
            tryPay(billNo);
        }
        if (config.getBoolean(AUTO_KEY, false)) {
            for (String billNo : mapper.billNosByStatus("CREATED")) {
                tryPay(billNo);
            }
        }
    }

    private void tryPay(String billNo) {
        try {
            payBill(billNo, 0);
        } catch (BizException e) {
            log.info("bill {} not paid by channel yet: {}", billNo, e.code());
        } catch (RuntimeException e) {
            log.error("bill {} channel payout failed", billNo, e);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
