package com.yuanyuan.growth.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 引流错误码（前缀 GRW_；平台 SPI 计划 G2）。自动检查不通过时 details.issues 带全部问题（{@link PostAdminApi.CheckIssue}）。 */
public enum GrowthError implements ErrorCode {
    /** 总开关 growth.enabled 关闭：后台只读。 */
    GRW_DISABLED(ErrorCategory.UNAVAILABLE, "Social posts are turned off."),
    GRW_POST_NOT_FOUND(ErrorCategory.NOT_FOUND, "The post was not found."),
    GRW_VARIANT_NOT_FOUND(ErrorCategory.NOT_FOUND, "The platform version of this post was not found."),
    /** 当前状态不允许这个操作（如已发布、已归档的帖子不能再改）。 */
    GRW_POST_STATE(ErrorCategory.CONFLICT, "This post cannot be changed in its current status."),
    GRW_VERSION_CONFLICT(ErrorCategory.CONFLICT, "The post was changed by someone else. Reload and try again."),
    /** 未审核通过的帖子不能排期、不能进入发布队列（主计划验收）。 */
    GRW_NOT_APPROVED(ErrorCategory.CONFLICT, "Only approved posts can be scheduled."),
    GRW_INVALID(ErrorCategory.INVALID_ARGUMENT, "Some fields are missing or invalid."),
    GRW_PLATFORM_INVALID(ErrorCategory.INVALID_ARGUMENT, "Choose at least one supported platform."),
    /** 文案命中内容红线或违禁词（经 agent 的 ContentGuardApi）。 */
    GRW_CONTENT_VIOLATION(ErrorCategory.BUSINESS_RULE, "The text breaks the content rules. Fix the highlighted parts."),
    /** 文案里的价格与当前售价不一致。 */
    GRW_PRICE_MISMATCH(ErrorCategory.BUSINESS_RULE, "A price in the text does not match the current selling price."),
    /** 引用商品可售库存低于下限（爆款超卖护栏）。 */
    GRW_STOCK_TOO_LOW(ErrorCategory.BUSINESS_RULE, "A product in this post is low on stock."),
    GRW_PRODUCT_NOT_ON_SALE(ErrorCategory.BUSINESS_RULE, "A product in this post is not on sale."),
    /** 素材未授权用于社媒、已撤销或已过期（经 agent 的 AssetApi）。 */
    GRW_ASSET_UNUSABLE(ErrorCategory.BUSINESS_RULE, "An image is not licensed for social media."),
    /** 超出平台字数、话题标签或图片数限制。 */
    GRW_PLATFORM_LIMIT(ErrorCategory.BUSINESS_RULE, "A platform version is over the length or image limit."),
    GRW_ACCOUNT_REQUIRED(ErrorCategory.BUSINESS_RULE, "Choose an active account for each platform."),
    GRW_ACCOUNT_NOT_FOUND(ErrorCategory.NOT_FOUND, "The social account was not found."),
    GRW_ACCOUNT_DUPLICATE(ErrorCategory.CONFLICT, "This account is already added."),
    GRW_CAMPAIGN_NOT_FOUND(ErrorCategory.NOT_FOUND, "The campaign was not found."),
    GRW_CAMPAIGN_CODE_INVALID(
            ErrorCategory.INVALID_ARGUMENT,
            "Campaign codes use 3 to 40 lowercase letters, digits or underscores, such as bf2026_kitchen."),
    GRW_CAMPAIGN_CODE_TAKEN(ErrorCategory.CONFLICT, "This campaign code is already used."),
    /** 发布提供方没有绑定、接入包未加载或不覆盖该账号的平台（G3）。 */
    GRW_PROVIDER_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "This publishing service is not available right now."),
    /** 授权回调的 state 无效或已过期（G3）。 */
    GRW_LINK_STATE_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "The authorization link expired. Start again from the accounts page."),
    /** 人工发布登记：变体没有待人工发的任务，或链接不是 https（G3）。 */
    GRW_MANUAL_NOT_DUE(ErrorCategory.CONFLICT, "This post is not waiting to be published by hand."),
    /** 渠道券码开关 growth.channel-coupon 关闭（G4）。 */
    GRW_COUPON_DISABLED(ErrorCategory.UNAVAILABLE, "Channel coupon codes are turned off."),
    /** 券模板不能用于渠道券码：须为发码分发、每人限 1、已启用（G4，防公开码被滥用）。 */
    GRW_COUPON_TEMPLATE_INVALID(
            ErrorCategory.BUSINESS_RULE, "Choose an active code coupon that each customer can use once."),
    GRW_BIO_ENTRY_NOT_FOUND(ErrorCategory.NOT_FOUND, "The link was not found."),
    GRW_GROUP_SALE_NOT_FOUND(ErrorCategory.NOT_FOUND, "This group pick was not found."),
    /** 已结束的群选不能再改（cn-#168）。 */
    GRW_GROUP_SALE_ENDED(ErrorCategory.CONFLICT, "This group pick has ended."),
    GRW_GROUP_SALE_CHANGED(ErrorCategory.CONFLICT, "Someone else changed this group pick. Reload and try again."),
    /** 发布条件不满足：1–8 件在售商品、卡片图、将来的截止时间、至少一个群。 */
    GRW_GROUP_SALE_NOT_READY(
            ErrorCategory.BUSINESS_RULE,
            "To publish, add 1 to 8 products on sale, a card image, a future end time and at least one group."),
    /** 卖家这期只开放一种配送方式，结算选了别的（cn-#169）。 */
    GRW_GROUP_SALE_EXPRESS_ONLY(ErrorCategory.BUSINESS_RULE, "These picks are delivered only. Switch to delivery."),
    GRW_GROUP_SALE_MODE_UNAVAILABLE(
            ErrorCategory.BUSINESS_RULE, "These picks can't be delivered this way. Choose another delivery method."),
    GRW_GROUP_SALE_PICKUP_ONLY(
            ErrorCategory.BUSINESS_RULE, "These picks are for store pickup only. Switch to store pickup."),
    GRW_GROUP_SALE_CHANNEL_TAKEN(ErrorCategory.CONFLICT, "This group is already added."),
    /** 小程序没配置，或微信没返回小程序码。 */
    GRW_GROUP_SALE_QR_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "The mini program code is not available right now."),
    /** 模板出图服务不可用（买家站内网地址或签名密钥未配置、渲染失败）。 */
    GRW_RENDER_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "Image templates are not available right now.");

    private final ErrorCategory category;
    private final String message;

    GrowthError(ErrorCategory category, String message) {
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
