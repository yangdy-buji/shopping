package com.yuanyuan.merchant.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 商家入驻与商家账号的错误码（变更 iteration-5 #1065）。 */
public enum MerchantError implements ErrorCode {
    /** 邮箱已经是某个商家的员工：一个邮箱只能属于一个商家。 */
    MERCHANT_EMAIL_TAKEN(ErrorCategory.CONFLICT, "This email address is already used by a seller account."),
    MERCHANT_EMAIL_INVALID(ErrorCategory.INVALID_ARGUMENT, "Enter a valid email address."),
    /** 验证码正确，但邮箱没有可用的商家账号（只有邮箱本人能看到这个结果）。 */
    MERCHANT_NO_ACCOUNT(ErrorCategory.FORBIDDEN, "There is no active seller account for this email address."),
    MERCHANT_STAFF_NOT_FOUND(ErrorCategory.NOT_FOUND, "Staff member not found."),
    /** 不能停用或降级自己，免得商家没人能登录。 */
    MERCHANT_STAFF_SELF(ErrorCategory.CONFLICT, "You can't disable your own account or change your own role."),
    /** 资料不完整或格式不对；details.field 指明字段。 */
    MERCHANT_APPLICATION_INVALID(ErrorCategory.INVALID_ARGUMENT, "Check the highlighted information and try again."),
    MERCHANT_APPLICATION_PENDING(ErrorCategory.CONFLICT, "Your information is already under review."),
    MERCHANT_APPLICATION_NOT_FOUND(ErrorCategory.NOT_FOUND, "Application not found."),
    MERCHANT_APPLICATION_REVIEWED(ErrorCategory.CONFLICT, "This application has already been reviewed."),
    /** 当前状态不允许这个操作（如暂停还没通过审核的商家）。 */
    MERCHANT_SELLER_STATE(ErrorCategory.CONFLICT, "This action isn't available in the seller's current status."),
    /** 第三方商家不能自己发布需要额外资质的类目（食品、生鲜、限龄）。 */
    MERCHANT_CATEGORY_RESTRICTED(
            ErrorCategory.FORBIDDEN, "This category needs extra permits. Contact us before listing in it."),
    /** 图片只收在本站上传的。 */
    MERCHANT_IMAGE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Upload the image here instead of linking to it."),
    /** 没有发货仓就建不了库存，也上不了架。 */
    MERCHANT_SHIPPING_REQUIRED(ErrorCategory.CONFLICT, "Add your ship-from address before adding products.");

    private final ErrorCategory category;
    private final String message;

    MerchantError(ErrorCategory category, String message) {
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
