package com.yuanyuan.payment.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 支付模块错误码（前缀 PAY_）。设计明确列出的码在前，其余为实现需要的最小集（变更 #20）。 */
public enum PaymentError implements ErrorCode {
    /** 同一支付单有处理中的尝试（如 3DS 进行中），不能再发起。 */
    PAY_IN_PROGRESS(ErrorCategory.CONFLICT, "A payment for this order is already in progress."),
    /** payableToken 的 payDeadline 已过，或 confirmPayment 时超过 expire_at + 1 分钟宽限（读时判定）。 */
    PAY_DEADLINE_EXCEEDED(ErrorCategory.BUSINESS_RULE, "The payment window for this order has closed."),
    /** 支付渠道不可用且无法降级（API 与鉴权规范 §3 示例）。 */
    PAY_CHANNEL_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "Payments are temporarily unavailable. Please try again shortly."),
    /** 退款超过该笔交易可退余额。 */
    PAY_REFUND_EXCEEDED(ErrorCategory.BUSINESS_RULE, "The refund amount exceeds the refundable balance."),
    /** 拒付处理中，暂停新退款。 */
    PAY_REFUND_ON_HOLD(ErrorCategory.CONFLICT, "Refunds are on hold while a dispute is open."),
    /** 已保存的支付方式被有效订阅占用（二期）。 */
    PAY_METHOD_IN_USE(ErrorCategory.CONFLICT, "This payment method is used by an active subscription."),
    /** payableToken / riskTicket 验签失败、过期或与支付单不一致。 */
    PAY_TOKEN_INVALID(ErrorCategory.INVALID_ARGUMENT, "The payment request is invalid. Please refresh and try again."),
    /** 支付单已关闭。 */
    PAY_ORDER_CLOSED(ErrorCategory.CONFLICT, "This order has been closed and can no longer be paid."),
    /** 支付单已支付。 */
    PAY_ALREADY_PAID(ErrorCategory.CONFLICT, "This order has already been paid."),
    PAY_ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Payment not found."),
    PAY_REFUND_NOT_FOUND(ErrorCategory.NOT_FOUND, "Refund not found."),
    /** 失败次数过多，须先完成人机验证。 */
    PAY_CAPTCHA_REQUIRED(ErrorCategory.RATE_LIMITED, "Please complete the verification and try again."),
    /** 支付方式身份与 riskTicket 不一致，或风控拒绝（BLOCK）；对买家只给通用提示。 */
    PAY_RISK_REJECTED(
            ErrorCategory.BUSINESS_RULE, "We couldn't process this payment. Please try a different payment method."),
    /** 渠道不支持该操作（如部分退款）。 */
    PAY_CAPABILITY_UNSUPPORTED(ErrorCategory.BUSINESS_RULE, "This operation is not supported for this payment method."),
    // ---- 迭代 4 追加：拒付后台 ----
    PAY_DISPUTE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Dispute not found."),
    /** 拒付已关闭或状态不允许该操作（已提交证据、已接受、已结案）。 */
    PAY_DISPUTE_STATE(ErrorCategory.CONFLICT, "This dispute can no longer be changed."),
    /** 接受拒付须双人复核：复核人不能是发起人，且须先有发起。 */
    PAY_DISPUTE_REVIEW_REQUIRED(ErrorCategory.FORBIDDEN, "A different reviewer must approve this action."),
    /** 证据为空或含不支持的字段。 */
    PAY_DISPUTE_EVIDENCE_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "The evidence is empty or contains unsupported fields."),
    /** 退款异常待办不存在（review 跟进 B 追加）。 */
    PAY_REFUND_EXCEPTION_NOT_FOUND(ErrorCategory.NOT_FOUND, "Refund exception not found."),
    /** 退款异常已处理，或退款单已不在可处理状态。 */
    PAY_REFUND_EXCEPTION_STATE(ErrorCategory.CONFLICT, "This refund exception has already been handled."),
    /** 该类退款异常不支持此处理动作。 */
    PAY_REFUND_EXCEPTION_ACTION_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "This action is not allowed for the refund exception."),
    /** 退款尝试建立已超过渠道幂等窗口（23 小时，Stripe 幂等键 24 小时有效）：不能按原尝试号重新提交，须到渠道后台核对后标记成功 / 失败（review 2026-12-21 S3）。 */
    PAY_REFUND_RESUBMIT_WINDOW_EXPIRED(
            ErrorCategory.CONFLICT,
            "The original refund request is more than 23 hours old and can no longer be resent safely. Check the refund in the payment provider dashboard, then mark it succeeded or failed."),
    // ---- 切片 P 追加（变更 iteration-4 #361–#366）：线下退款、对账差异、已保存的支付方式 ----
    /** 资金操作须双人复核：须先有发起，复核人不能是发起人（线下退款、对账差异处置）。 */
    PAY_REVIEW_REQUIRED(ErrorCategory.FORBIDDEN, "A different reviewer must approve this action."),
    /** 退款单当前状态不允许该操作（如非失败状态发起重试或线下退款、非待复核状态复核）。 */
    PAY_REFUND_STATE(ErrorCategory.CONFLICT, "This refund can no longer be changed."),
    /** 线下退款登记缺少渠道（支票 / 银行转账）或流水号。 */
    PAY_OFFLINE_REFUND_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "Choose check or bank transfer and enter the reference number."),
    /** 对账差异不存在。 */
    PAY_RECONCILE_DIFF_NOT_FOUND(ErrorCategory.NOT_FOUND, "Reconciliation difference not found."),
    /** 对账差异当前状态不允许该操作（已处置、待复核中再次处置等）。 */
    PAY_RECONCILE_DIFF_STATE(ErrorCategory.CONFLICT, "This reconciliation difference can no longer be changed."),
    /** 对账参数不合法（渠道不支持、日期不是过去的日子）。 */
    PAY_RECONCILE_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "Reconciliation can only run for a past day of a supported channel."),
    /** 已保存的支付方式不存在、已删除或不属于当前买家。 */
    PAY_METHOD_NOT_FOUND(
            ErrorCategory.NOT_FOUND, "This saved card is no longer available. Please choose another payment method."),
    // ---- 迭代 5 切片 5E：PayPal ----
    /** PayPal 订单不存在、未批准、已被使用或不属于该买家：须重新在 PayPal 批准。 */
    PAY_WALLET_ORDER_INVALID(
            ErrorCategory.INVALID_ARGUMENT,
            "Your PayPal approval is no longer valid. Please choose PayPal and approve again."),
    /** PayPal 订单金额与应付金额不一致（价格在批准后变化）：不扣款，须按新金额重新批准。 */
    PAY_AMOUNT_MISMATCH(
            ErrorCategory.BUSINESS_RULE, "Your order total changed. Please review it and approve the payment again."),
    /** 应付为 0 的订单不走支付渠道（零元单，变更 iteration-5 #781）：收到渠道支付请求时拒绝，由交易改走内部“无需支付”。 */
    PAY_ZERO_AMOUNT_NO_CHANNEL(
            ErrorCategory.BUSINESS_RULE, "No payment is needed for this order. Please refresh and place it again."),
    /**
     * 应付 $0.01–$0.49 选了卡类（卡、Apple Pay、Google Pay）：低于银行卡最低扣款 $0.50（{@code CardMinimum}），不调 Stripe，
     * 请买家改用 PayPal（变更 iteration-5 #782）。
     */
    PAY_AMOUNT_BELOW_CARD_MINIMUM(
            ErrorCategory.BUSINESS_RULE,
            "Card payments need an order total of at least $0.50. Please pay with PayPal."),
    /** 小程序里用微信支付却查不到付款人 openid（没在该小程序登录过）：请买家重新登录小程序（中国站 C3-1c，cn-#31）。 */
    PAY_WECHAT_PAYER_REQUIRED(
            ErrorCategory.BUSINESS_RULE, "Please sign in with WeChat again before paying with WeChat Pay."),
    /** 小程序发货信息上传记录不存在（cn-#36）。 */
    PAY_SHIPPING_UPLOAD_NOT_FOUND(ErrorCategory.NOT_FOUND, "Shipping info upload not found."),
    /** 只有失败的发货信息上传可以重试（cn-#36）。 */
    PAY_SHIPPING_UPLOAD_NOT_RETRYABLE(
            ErrorCategory.BUSINESS_RULE, "Only a failed shipping info upload can be retried."),
    /** 本站点没有可给商家转账的渠道，或渠道没配好（iteration-5 #1068）。 */
    PAY_SELLER_PAYOUT_UNAVAILABLE(ErrorCategory.BUSINESS_RULE, "Seller payouts are not available on this site."),
    PAY_SELLER_ACCOUNT_NOT_READY(
            ErrorCategory.BUSINESS_RULE, "The seller has not finished setting up their payout account."),
    PAY_SELLER_TRANSFER_NOT_FOUND(ErrorCategory.NOT_FOUND, "No completed transfer was found for this statement."),
    PAY_SELLER_REVERSAL_EXCEEDS(
            ErrorCategory.BUSINESS_RULE, "The amount is more than what is left of the original transfer."),
    /** details.field 是哪一项；渠道拒收时没有（iteration-5 #1072）。 */
    PAY_SELLER_APPLYMENT_INVALID(
            ErrorCategory.BUSINESS_RULE, "Some of the details were not accepted. Please check them and try again."),
    PAY_SELLER_APPLYMENT_IN_PROGRESS(
            ErrorCategory.BUSINESS_RULE, "This application is already submitted and is being processed.");

    private final ErrorCategory category;
    private final String message;

    PaymentError(ErrorCategory category, String message) {
        this.category = category;
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public ErrorCategory category() {
        return category;
    }

    @Override
    public String defaultMessage() {
        return message;
    }
}
