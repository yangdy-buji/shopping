package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.paytoken.PayableToken;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 买家订单（交易“服务接口”BuyerOrderApi；调用方 web-buyer，userId 由接口层从登录态填入）。订单不属于该用户时 TRADE_ORDER_NOT_FOUND。
 *
 * <p>迭代 2：list、detail、cancel（仅待支付）、checkPayable。迭代 3：cancel 扩展到付款后（签名不变）、改地址 previewAddressChange / changeAddress
 * （default 方法，实现随切片 4，变更 iteration-3 #23）；rebuy、receipt 未排入迭代 3。
 */
public interface BuyerOrderApi {

    /** 子单卡片列表（按创建时间倒序）。 */
    PageResult<OrderCardView> list(long userId, BuyerOrderTab tab, PageQuery page);

    /** 子单详情，含 actions。 */
    OrderDetailView detail(long userId, String orderNo);

    /**
     * 取消。待支付：先调支付 tryClose，CLOSABLE 则按父单关闭全部子单、释放库存与营销占用、发 OrderClosed（reason = BUYER_CANCEL）；
     * PAYING 抛 TRADE_PAYMENT_IN_PROGRESS。已付款未出库（迭代 3）：冷静期内发 OrderCancelRequested（BUYER_CANCEL_IN_COOLING，售后免审拦截后立即退款），
     * 冷静期后发 OrderCancelRequested（BUYER_CANCEL_REQUEST，拦截成功才退款，失败转退货并告知）；已有包裹出库抛 TRADE_CANCEL_NOT_ALLOWED。
     * 部分商品取消一期不支持。幂等：订单号 + 状态（已关闭或已有取消请求直接返回）。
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

    // ---------------- 迭代 3 追加：付款后改收货地址（专题“交易状态机与钱货一致性”§8） ----------------

    /**
     * 改地址预览：校验付款后、全部实物子单未出库、次数未满（履约 checkAddressModifiable、verifyAddress、可达性），按 ADDRESS_CHANGE 模式重算运费、
     * 销售税与预计送达。不可改时 modifiable = false 并给 reasonCode：OUTBOUND / LIMIT_REACHED / FEE_INCREASED / UNDELIVERABLE / SERVICE_NOT_COVERED / DISPUTE_HOLD。
     */
    default AddressChangePreview previewAddressChange(long userId, String parentOrderNo, long addressId) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /**
     * 改地址：RiskApi.assess（ORDER_ADDRESS_CHANGE）→ 履约 updateReceiver 更新全部未出库发货单 → 本地事务更新收货快照、address_version + 1、
     * 写 order_address_change、发 OrderAddressChanged；应付减少则以变更单号为 bizNo 调支付 refund（ADDRESS_CHANGE），成功后记退款账本并发 OrderAdjustmentRefunded。
     * 幂等键 requestId；版本不一致 TRADE_ADDRESS_VERSION_CONFLICT；风控 CHALLENGE 时 RISK_CHALLENGE_REQUIRED（带 challengeToken 重试）。
     */
    default AddressChangeResult changeAddress(ChangeAddressCommand cmd) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    record ChangeAddressCommand(
            String requestId,
            long userId,
            String parentOrderNo,
            long addressId,
            int expectedVersion,
            String challengeToken,
            String clientIp,
            String deviceId) {}

    /** 子单费用差额（负数 = 减少）。 */
    record OrderFeeDiff(String orderNo, Money freightDiff, Money taxDiff) {}

    /**
     * @param refundAmount 应退差额（各子单减少之和），无则为 0
     * @param newLatestDelivery 新地址下的预计送达上限
     * @param remainingChanges 剩余可改次数
     */
    record AddressChangePreview(
            boolean modifiable,
            String reasonCode,
            List<OrderFeeDiff> diffs,
            Money refundAmount,
            LocalDate newLatestDelivery,
            int addressVersion,
            int remainingChanges) {}

    /** @param refundNo 有差额退款时的退款单号，退款结果异步 */
    record AddressChangeResult(String changeNo, int addressVersion, Money refundAmount, String refundNo) {}
}
