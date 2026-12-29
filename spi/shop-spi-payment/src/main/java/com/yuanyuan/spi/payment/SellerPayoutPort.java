package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 商家收款端口（契约 1.4，多商家美国站 iteration-5 #1068）：为第三方商家在渠道开收款账户，把平台代收的货款转给商家，必要时撤回已转的款。
 * 身份材料与银行账户由渠道的开户页收集，不经过平台。
 *
 * <p>转账与撤回的业务结果（成功、平台或商家余额不足、渠道拒绝）放在返回值里；网络超时、5xx 仍抛 UNKNOWN_OUTCOME，平台用同一单号、同一次数重发。
 */
public interface SellerPayoutPort {

    /** 建收款账户；同一 sellerRef 重发返回同一账户。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    PayoutAccount createAccount(CallContext ctx, PayoutAccountRequest request);

    /** 渠道开户页的一次性链接，几分钟内有效，不保存。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    String onboardingLink(CallContext ctx, String channelAccountId, String returnUrl, String refreshUrl);

    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    PayoutAccount queryAccount(CallContext ctx, String channelAccountId);

    /** 从平台余额转给商家账户。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    PayoutResult transfer(CallContext ctx, PayoutTransferRequest request);

    /** 从商家账户撤回一笔已完成的转账（可部分）。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    PayoutResult reverse(CallContext ctx, PayoutReversalRequest request);
}
