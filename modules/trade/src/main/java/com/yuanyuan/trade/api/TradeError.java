package com.yuanyuan.trade.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 交易模块错误码（前缀 TRADE_，结算子前缀 CHECKOUT_；总纲 §11 与 ErrorCodePrefix 登记）。设计明确列出的码在前；购物车的 CART_NOT_ALLOWED 前缀未登记，写为 TRADE_CART_NOT_ALLOWED；其余为迭代 2 需要的最小集（变更 #20）。 */
public enum TradeError implements ErrorCode {
    /** 提交时金额与快照或 expectedPayAmount 不一致、或快照已过期；details 带最新 CheckoutResult 与新 submitToken。 */
    TRADE_PRICE_CHANGED(ErrorCategory.CONFLICT, "Prices have changed. Please review your order before placing it."),
    /** SUBMIT 遇阻断类计价警告（details.code 为第一个阻断警告码）。 */
    TRADE_SUBMIT_BLOCKED(
            ErrorCategory.BUSINESS_RULE, "Some items in your order can't be purchased. Please review your order."),
    /** 主商品缺货（由库存 StockShortageException 转换，details.lines 为缺货行）。 */
    TRADE_STOCK_NOT_ENOUGH(ErrorCategory.BUSINESS_RULE, "Some items are out of stock."),
    /** 状态机不允许的迁移。 */
    TRADE_STATUS_INVALID(ErrorCategory.CONFLICT, "This order can no longer be changed."),
    /** OrderActionPolicy.check 不允许，reason 同 evaluate。 */
    TRADE_ACTION_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This action is not available for this order."),
    /** 订单不存在或不属于当前用户（API 与鉴权规范 §3 示例）。 */
    TRADE_ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Order not found."),
    /** 改地址（迭代 3）。 */
    TRADE_ADDRESS_LOCKED(ErrorCategory.BUSINESS_RULE, "The shipping address for this order can no longer be changed."),
    /** 自动完成未到期（迭代 3）。 */
    TRADE_NOT_DUE(ErrorCategory.CONFLICT, "This order is not yet due for completion."),
    /** gift_only、预售、能力位不可加购的 offer。 */
    TRADE_CART_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This item can't be added to the cart."),
    /** 购物车行数超过上限（游客 50 行）。 */
    TRADE_CART_FULL(ErrorCategory.BUSINESS_RULE, "Your cart is full. Please remove some items first."),
    TRADE_CART_LINE_NOT_FOUND(ErrorCategory.NOT_FOUND, "This item is no longer in your cart."),
    /** 本迭代不支持的购物车操作类型。 */
    TRADE_CART_ACTION_UNSUPPORTED(ErrorCategory.INVALID_ARGUMENT, "This action is not supported."),
    /** 限购超限（提交时计数失败）。 */
    TRADE_LIMIT_EXCEEDED(ErrorCategory.BUSINESS_RULE, "You've reached the purchase limit for this item."),
    /** 取消或关单时支付 tryClose 返回 PAYING。 */
    TRADE_PAYMENT_IN_PROGRESS(
            ErrorCategory.CONFLICT, "A payment for this order is in progress. Please try again in a few minutes."),
    /** checkPayable 时已过 pay_deadline。 */
    TRADE_PAY_DEADLINE_PASSED(ErrorCategory.BUSINESS_RULE, "The payment window for this order has closed."),
    /** 同一 submitToken 正在处理（并发重复提交）。 */
    TRADE_SUBMIT_IN_PROGRESS(ErrorCategory.CONFLICT, "Your order is being placed. Please wait."),
    /** 实物分组没有收货地址。 */
    TRADE_ADDRESS_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "Please add a shipping address."),
    TRADE_LIMIT_RULE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The purchase limit rule is invalid."),
    /** 会话过期；details.source 为 FROM_CART / BUY_NOW / REORDER，前端按来源跳转。 */
    CHECKOUT_SESSION_EXPIRED(ErrorCategory.GONE, "Your checkout session has expired."),
    CHECKOUT_SESSION_FORBIDDEN(ErrorCategory.FORBIDDEN, "This checkout session belongs to another account."),
    /** expectVersion 不一致；details 带最新 CheckoutResult。 */
    CHECKOUT_VERSION_CONFLICT(ErrorCategory.CONFLICT, "This page has been updated. Please review the latest details."),
    /** 未知或本迭代不支持的操作类型。 */
    CHECKOUT_ACTION_UNSUPPORTED(ErrorCategory.INVALID_ARGUMENT, "This action is not supported."),
    /** 操作校验失败；details 带失败操作的序号与原因。 */
    CHECKOUT_ACTION_INVALID(ErrorCategory.INVALID_ARGUMENT, "This change couldn't be applied."),
    /** submitToken 不属于会话当前版本或已作废。 */
    CHECKOUT_SUBMIT_TOKEN_INVALID(ErrorCategory.CONFLICT, "Please review your order and try again."),
    /** 待付款订单达到配额（账号、地址、设备任一维度，默认 3 笔；专题“防恶意占库存与限购”§2）。切片 4 追加。 */
    TRADE_UNPAID_QUOTA_EXCEEDED(
            ErrorCategory.BUSINESS_RULE, "You have too many unpaid orders. Please pay for or cancel an existing order first."),
    /** 风控拦截下单或付款（通用提示，不透露规则）。切片 4 追加。 */
    TRADE_RISK_BLOCKED(ErrorCategory.FORBIDDEN, "We couldn't process this order. Please contact customer support."),
    /** 风控要求人机验证但令牌缺失或无效。切片 4 追加。 */
    TRADE_CHALLENGE_REQUIRED(ErrorCategory.BUSINESS_RULE, "Please complete the verification and try again.");

    private final ErrorCategory category;
    private final String message;

    TradeError(ErrorCategory category, String message) {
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
