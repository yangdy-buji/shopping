package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 履约模块错误码（前缀 FUL_）。设计明确列出的码在前（多数随迭代 3 使用）；运费模板相关为迭代 2 需要的最小集（变更 #20）。 */
public enum FulfillmentError implements ErrorCode {
    /** 商家发货弹窗的地址版本与当前不一致。 */
    FUL_ADDRESS_CHANGED(ErrorCategory.CONFLICT, "The shipping address has changed. Please refresh."),
    FUL_STATE_INVALID(ErrorCategory.CONFLICT, "This shipment is not in a valid state for this operation."),
    FUL_SELLER_SHIP_FORBIDDEN(ErrorCategory.FORBIDDEN, "This shipment must be shipped by the platform warehouse."),
    FUL_ALREADY_HANDED_OVER(ErrorCategory.CONFLICT, "This package has already been handed over to the carrier."),
    FUL_FREIGHT_TEMPLATE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Shipping template not found."),
    /** 规则缺少 ALL 兜底区域、首重 / 续重非法或服务级别重复。 */
    FUL_FREIGHT_TEMPLATE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The shipping template is invalid."),
    /** expectedVersion 不一致。 */
    FUL_FREIGHT_TEMPLATE_CONFLICT(
            ErrorCategory.CONFLICT, "The shipping template was modified. Please refresh and try again."),
    // ---- 迭代 3 追加（变更 iteration-3 #32） ----
    FUL_DELIVERY_NOT_FOUND(ErrorCategory.NOT_FOUND, "Shipment not found."),
    FUL_PACKAGE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Package not found."),
    /** 扫码出库时运单号不属于任何待出库包裹。 */
    FUL_TRACKING_NOT_FOUND(ErrorCategory.NOT_FOUND, "No package matches this tracking number."),
    /** 运单号不符合承运商格式。 */
    FUL_TRACKING_NO_INVALID(ErrorCategory.INVALID_ARGUMENT, "The tracking number format is invalid for this carrier."),
    /** 运单号已被其他发货单或售后单使用（全局唯一）。 */
    FUL_TRACKING_NO_REUSED(ErrorCategory.CONFLICT, "This tracking number has already been used."),
    /** 揽收后或发货超过 24 小时，或已改过一次。 */
    FUL_TRACKING_UPDATE_DENIED(ErrorCategory.BUSINESS_RULE, "The tracking number can no longer be changed."),
    /** 发货单处于售后暂停（aftersale_hold）或行已被拦截：禁止发货。 */
    FUL_AFTERSALE_HOLD(ErrorCategory.CONFLICT, "This shipment is on hold for a refund or cancellation."),
    /** 改地址待人工复核（risk_hold）。 */
    FUL_RISK_HOLD(ErrorCategory.CONFLICT, "This shipment is on hold for review."),
    /** 支付单拒付中（dispute_hold，迭代 4）：禁止打单与发货。 */
    FUL_DISPUTE_HOLD(ErrorCategory.CONFLICT, "This shipment is on hold due to a payment dispute."),
    /** 子单已关闭（已全额退款）。 */
    FUL_ORDER_CLOSED(ErrorCategory.CONFLICT, "This order has been closed."),
    /**
     * 子单已付款、发货单还没生成（OrderPaid 监听异步建履约单）：拦截不能判失败，稍后重试。系统发起的取消由事件补投重来
     * （售后 AftersaleEventListener），买家手动申请提示稍后再试（2026-12-18 中国站蓝绿验证发现）。
     */
    FUL_DELIVERY_NOT_READY(
            ErrorCategory.CONFLICT, "Your order is still being prepared. Please try again in a few minutes."),
    /** 购买面单失败（地址无效、缺重量、无可用服务、余额不足、渠道异常）；details 带 LabelFailReason。 */
    FUL_LABEL_FAILED(ErrorCategory.BUSINESS_RULE, "We couldn't create a shipping label."),
    /** 退货面单生成失败（超重超尺寸等转人工）。 */
    FUL_RETURN_LABEL_FAILED(
            ErrorCategory.BUSINESS_RULE, "We couldn't create a return label. Our team will contact you."),
    FUL_DELAY_NOTICE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Delay notice not found."),
    /** 延迟通知已回复、已过截止或不是最新一次。 */
    FUL_DELAY_RESPONSE_CLOSED(ErrorCategory.CONFLICT, "This delay notice can no longer be answered."),
    /** 延迟通知邮件的签名链接无效或已过期（迭代 6 切片 6C）。 */
    FUL_DELAY_LINK_INVALID(ErrorCategory.NOT_FOUND, "This link is invalid or has expired. Sign in to see your order."),
    /** 新的预计发货日早于当前期限或已过当前期限。 */
    FUL_SHIP_BY_INVALID(ErrorCategory.INVALID_ARGUMENT, "The new ship-by date is invalid."),
    FUL_HANDOVER_EMPTY(ErrorCategory.BUSINESS_RULE, "There are no packages to hand over."),
    /** 发货规则缺兜底、区间重叠或服务未知。 */
    FUL_SHIPPING_RULE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The shipping rules are invalid."),
    /** 发货规则或发货设置的 expectedVersion 不一致。 */
    /** 发货地址不完整或格式不对（中国站 C4-2d2，cn-#47）。 */
    FUL_SHIP_FROM_INVALID(ErrorCategory.INVALID_ARGUMENT, "The ship-from address is incomplete or invalid."),
    FUL_SETTING_CONFLICT(ErrorCategory.CONFLICT, "The settings were modified. Please refresh and try again."),
    /** 不能设为当前物流提供方：本部署没启用、能力不全或凭证不全（中国站，cn-#126）。 */
    FUL_LOGISTICS_PROVIDER_UNAVAILABLE(
            ErrorCategory.BUSINESS_RULE,
            "This shipping provider can't be used right now. Check its setup and try again."),
    /** 发货数量不合法：包裹行数量须为正且不超过该行未发数量（2026-11-02 review 跟进 D，原误用 FUL_AFTERSALE_HOLD）。 */
    FUL_SHIP_QUANTITY_INVALID(ErrorCategory.BUSINESS_RULE, "The quantity exceeds what is left to ship for this item."),
    // ---- 门店自提（变更 cn-#144） ----
    FUL_PICKUP_NOT_FOUND(ErrorCategory.NOT_FOUND, "Pickup order not found."),
    /** 取货码或标签码不对、已过期，或手机后 4 位不匹配。 */
    FUL_PICKUP_CODE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The pickup code is invalid or has expired."),
    /** 包裹标签无效，或已补打换新。 */
    FUL_PICKUP_LABEL_INVALID(ErrorCategory.NOT_FOUND, "This parcel label is no longer valid."),
    /** 扫到别人的包裹：不给任何订单信息。 */
    FUL_PICKUP_NOT_YOURS(ErrorCategory.FORBIDDEN, "This isn't your parcel."),
    /** 现在不能备好、交货、延长或确认到期；变体给出原因。 */
    FUL_PICKUP_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This isn't allowed for this pickup order right now."),
    /** 同城即时配送单（cn-#170）不存在或不属于该卖家。 */
    FUL_INSTANT_NOT_FOUND(ErrorCategory.NOT_FOUND, "Instant delivery not found."),
    /** 同城即时配送单当前不能这样操作，变体给出原因。 */
    FUL_INSTANT_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This isn't allowed for this instant delivery right now."),
    // ---- 迭代 5 切片 5A：服务券与数字凭证（变更 iteration-5 #1–#29） ----
    /** 虚拟商品履约配置（offer.fulfillment_config）不合法；变体见 {@link VirtualConfig.Issue}。 */
    FUL_CONFIG_INVALID(ErrorCategory.INVALID_ARGUMENT, "The fulfillment settings for this item are invalid."),
    FUL_VOUCHER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Voucher not found."),
    /** 券状态、有效期、门店范围或单次上限不允许核销；变体给出原因。 */
    FUL_VOUCHER_NOT_REDEEMABLE(ErrorCategory.BUSINESS_RULE, "This voucher can't be redeemed."),
    /** 扫码令牌验签失败或已过期、备用码或手机后 4 位不匹配。 */
    FUL_REDEEM_CODE_INVALID(
            ErrorCategory.INVALID_ARGUMENT,
            "The voucher code is invalid or has expired. Ask the customer to refresh it."),
    /** 核销已撤销或超过撤销时限。 */
    FUL_REDEMPTION_REVERSE_DENIED(ErrorCategory.BUSINESS_RULE, "This redemption can no longer be reversed."),
    FUL_REDEMPTION_NOT_FOUND(ErrorCategory.NOT_FOUND, "Redemption not found."),
    FUL_CREDENTIAL_NOT_FOUND(ErrorCategory.NOT_FOUND, "Code not found."),
    /** 查看凭证前须完成二次验证（验证令牌缺失或过期）。 */
    FUL_CREDENTIAL_VERIFY_REQUIRED(ErrorCategory.FORBIDDEN, "Please verify your identity to view this code."),
    /** 凭证已作废（已退款或商家作废）。 */
    FUL_CREDENTIAL_VOIDED(ErrorCategory.CONFLICT, "This code is no longer valid."),
    /** 凭证池可用数不足。 */
    FUL_CREDENTIAL_POOL_EMPTY(ErrorCategory.BUSINESS_RULE, "This item is temporarily out of stock."),
    /** 凭证导入文件为空、行过长或超过单批上限。 */
    FUL_CREDENTIAL_IMPORT_INVALID(ErrorCategory.INVALID_ARGUMENT, "The code file is invalid."),
    /** 虚拟商品不可退：不可退商品、凭证已查看、无剩余次数、尚未发放等；变体给出原因。 */
    FUL_REFUND_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This item can't be refunded."),
    // ---- 上门服务（迭代 6 切片 6A）----
    FUL_SLOT_FULL(ErrorCategory.CONFLICT, "That time slot just filled up. Please pick another."),
    FUL_SERVICE_NOT_COVERED(ErrorCategory.BUSINESS_RULE, "This service isn't available at your address."),
    FUL_RESCHEDULE_TOO_LATE(
            ErrorCategory.BUSINESS_RULE, "Appointments can't be changed within 24 hours. Please contact us."),
    FUL_WORK_ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Service appointment not found."),
    FUL_WORK_ORDER_STATE(ErrorCategory.CONFLICT, "This service appointment can't be changed right now."),
    FUL_PROOF_REQUIRED(ErrorCategory.BUSINESS_RULE, "Proof is required to record this."),
    FUL_PROOF_FILE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The photo is invalid. Please upload it again."),
    FUL_LICENSE_INVALID(ErrorCategory.BUSINESS_RULE, "The provider or technician has no valid license for this job."),
    FUL_PROVIDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Service provider not found."),
    FUL_PROVIDER_INVALID(ErrorCategory.INVALID_ARGUMENT, "The service provider settings are invalid."),
    /** 直发待办的处理与当前状态不符（平台 SPI 计划 S8，platform-spi #397）。 */
    FUL_DROPSHIP_ISSUE_STATE(ErrorCategory.CONFLICT, "This dropship shipment has no matching issue to handle.");

    private final ErrorCategory category;
    private final String message;

    FulfillmentError(ErrorCategory category, String message) {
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
