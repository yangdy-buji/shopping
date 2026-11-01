package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.paytoken.PayableToken;
import java.time.Instant;
import java.util.List;

/**
 * 买家订单（交易“服务接口”BuyerOrderApi；调用方 web-buyer，userId 由接口层从登录态填入）。订单不属于该用户时 TRADE_ORDER_NOT_FOUND。
 *
 * <p>迭代 2：list、detail、cancel（仅待支付）、checkPayable。付款后取消（冷静期一键取消 / 申请取消）、改地址 previewAddressChange / changeAddress、
 * rebuy、receipt 随迭代 3 加入。
 */
public interface BuyerOrderApi {

    /** 子单卡片列表（按创建时间倒序）。 */
    PageResult<OrderCardView> list(long userId, BuyerOrderTab tab, PageQuery page);

    /** 子单详情，含 actions。 */
    OrderDetailView detail(long userId, String orderNo);

    /**
     * 取消。迭代 2 只支持待支付：先调支付 tryClose，CLOSABLE 则按父单关闭全部子单、释放库存与营销占用、发 OrderClosed（reason = BUYER_CANCEL）；
     * PAYING 抛 TRADE_PAYMENT_IN_PROGRESS。已付款的取消（OrderCancelRequested）随迭代 3。幂等：订单号 + 状态（已关闭直接返回）。
     */
    void cancel(long userId, String orderNo, String reason);

    /** 去支付前校验（待支付父单重新支付）：返回应付与剩余时间，payable 时签发 payableToken。 */
    PayableView checkPayable(long userId, String parentOrderNo);

    /**
     * 重新支付（待支付父单“去支付”；切片 4 追加，契约原只有 checkPayable）：校验仍可支付后按“下单即支付”同一编排调用支付
     * startPayment(payableToken) → preparePaymentMethod → checkPaymentRisk → confirmPayment；不新建订单、不延长 pay_deadline。
     * 不可支付时 TRADE_PAY_DEADLINE_PASSED / TRADE_STATUS_INVALID。
     */
    CheckoutApi.SubmitOrderView pay(PayCommand cmd);

    /** @param requestId 前端幂等键（Idempotency-Key），同一键重复调用复用支付尝试 */
    record PayCommand(
            long userId,
            String parentOrderNo,
            CheckoutApi.PaymentMethodConfirmation paymentMethod,
            String captchaToken,
            String requestId,
            String clientIp,
            String sessionId,
            String deviceId) {}

    /** @param statusText 按买家视角的阶段文案 */
    record OrderCardView(
            String orderNo,
            String parentOrderNo,
            OrderStatus status,
            String statusText,
            List<LineView> lines,
            Money payAmount,
            List<ActionView> actions,
            Instant createdAt) {}

    /**
     * @param notPayableReason 如 CLOSED / PAID / DEADLINE_PASSED
     * @param bizType NORMAL / RENEWAL
     * @param payableToken payable 时签发
     */
    record PayableView(
            String parentOrderNo,
            long userId,
            Money amount,
            Instant payDeadline,
            boolean payable,
            String notPayableReason,
            String bizType,
            PayableToken payableToken) {}
}
