package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 合单支付的分账端口（契约 1.5，多商家中国站 iteration-5 #1070）：买家付的钱冻结在商家账户里，平台按结算单分走应得的部分，剩下的解冻给商家。
 *
 * <p>单号都由平台给，同一单号重复调用只生效一次。渠道多为异步处理：返回 PROCESSING 时平台过一会儿用同样的参数再调，直到有终态。
 * 渠道明确拒绝放在返回值里；网络超时、5xx 抛 UNKNOWN_OUTCOME。
 */
public interface SplitSettlementPort {

    /** 这笔子单还冻结着、可以分的钱（已扣渠道手续费和已退款）。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    Money frozen(CallContext ctx, SplitRef split);

    /** 平台补差给商家，须在分账之前；一笔子单最多补一次。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    PayoutResult subsidize(CallContext ctx, SplitRef split, String subsidyNo, Money amount);

    /** 平台分走 {@code platformShare}（可为 0），分账成功后把剩余冻结的钱全部解冻给商家。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    PayoutResult settle(CallContext ctx, SplitRef split, String settleNo, Money platformShare);

    /** 把已分给平台的钱退回商家账户（分账后买家退款时用）。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    PayoutResult giveBack(CallContext ctx, SplitRef split, String settleNo, String returnNo, Money amount);
}
