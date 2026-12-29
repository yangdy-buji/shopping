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
    /** gift_only、预售、能力位不可加购的 offer。 */
    TRADE_CART_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This item can't be added to the cart."),
    /** 买家选择的扩展属性不合法（设计 EXT_ATTR_INVALID）。 */
    TRADE_EXT_ATTR_INVALID(ErrorCategory.INVALID_ARGUMENT, "That option isn't available for this item."),
    /** 必选的扩展属性没有选（设计 EXT_ATTR_REQUIRED）。 */
    TRADE_EXT_ATTR_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "Choose the required options for this item."),
    /** 定义不允许这次打标（变体见 TRADE_ORDER_TAG_NOT_ALLOWED.*）。 */
    TRADE_ORDER_TAG_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This tag can't be applied to this order."),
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
    /** 到店自提没有同意“逾期未取不退款”（cn-#144）。 */
    TRADE_PICKUP_TERMS_REQUIRED(
            ErrorCategory.INVALID_ARGUMENT, "Please confirm the store pickup terms before you pay."),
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
            ErrorCategory.BUSINESS_RULE,
            "You have too many unpaid orders. Please pay for or cancel an existing order first."),
    // ---- 迭代 3 追加（变更 iteration-3 #32）；改地址不可改（已出库）沿用 TRADE_ADDRESS_LOCKED ----
    /** 每个父单最多改 2 次地址。 */
    TRADE_ADDRESS_CHANGE_LIMIT(
            ErrorCategory.BUSINESS_RULE, "The shipping address can only be changed twice per order."),
    /** 改地址使任一子单应付增加（一期不补款）；details 带增加金额。 */
    TRADE_ADDRESS_FEE_INCREASED(
            ErrorCategory.BUSINESS_RULE,
            "This change would increase your order total. You can cancel for free and place a new order."),
    /** 新地址不可达（配送限制、PO Box、APO/FPO、送装服务不覆盖）。 */
    TRADE_ADDRESS_UNDELIVERABLE(ErrorCategory.BUSINESS_RULE, "We can't ship this order to the new address."),
    /** expectedVersion 与当前地址版本不一致。 */
    TRADE_ADDRESS_VERSION_CONFLICT(ErrorCategory.CONFLICT, "The shipping address has changed. Please refresh."),
    /** 付款后取消：已有包裹出库（转为退货流程），或已有进行中的取消 / 售后。 */
    TRADE_CANCEL_NOT_ALLOWED(
            ErrorCategory.BUSINESS_RULE,
            "This order can no longer be canceled. You can request a return after delivery."),
    /** 支付拒付中：暂停改地址与取消。 */
    TRADE_DISPUTE_HOLD(ErrorCategory.CONFLICT, "This order is under a payment dispute."),
    /** 零元单（应付为 0）超过每账号每业务日上限（sys_config trade.zero-pay.daily-limit，变更 iteration-5 #781）；提交时拦截，不落单。 */
    TRADE_ZERO_PAY_DAILY_LIMIT(
            ErrorCategory.BUSINESS_RULE,
            "You've reached today's limit for orders with no payment due. Please try again tomorrow."),
    /** 测试商品与普通商品不能同单（变更 iteration-5 #1056）：订单整单算不算测试单要说得清。 */
    TRADE_TEST_ITEMS_MIXED(
            ErrorCategory.BUSINESS_RULE,
            "Test items must be ordered separately. Remove them, or order only test items."),
    /** 平台入驻商家的商品与平台自己卖的商品货款进不同账户，中国站要分开下单（iteration-5 #1071）。 */
    TRADE_SELLERS_MIXED(
            ErrorCategory.BUSINESS_RULE,
            "Items sold by marketplace sellers must be ordered separately from items sold by us. Please check out one"
                    + " group at a time."),
    /** 邀约内测（cn-#108）：账号手机号不在受邀名单里，不能进结算、不能提交订单。 */
    TRADE_INVITE_ONLY(
            ErrorCategory.BUSINESS_RULE,
            "Ordering is by invitation only for now. Email us at the address at the bottom of the page to request one.");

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
