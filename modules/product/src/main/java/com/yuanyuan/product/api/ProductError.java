package com.yuanyuan.product.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 商品模块错误码（前缀 PRODUCT_；价格子域用 PRICE_）。message 是面向用户的英文文案。 */
public enum ProductError implements ErrorCode {
    PRODUCT_CATEGORY_NOT_FOUND(ErrorCategory.NOT_FOUND, "Category not found."),
    PRODUCT_CATEGORY_IN_USE(
            ErrorCategory.BUSINESS_RULE, "This category already has products and can't be changed this way."),
    /** 删除类目：先删子类目（变更 iteration-5 #1054，下同）。 */
    PRODUCT_CATEGORY_HAS_CHILDREN(ErrorCategory.BUSINESS_RULE, "Delete the subcategories first."),
    PRODUCT_CATEGORY_NOT_LEAF(ErrorCategory.BUSINESS_RULE, "Please choose a leaf category."),
    PRODUCT_CATEGORY_DEPTH(ErrorCategory.BUSINESS_RULE, "Categories can be at most 3 levels deep."),
    PRODUCT_CATEGORY_DISABLED(ErrorCategory.BUSINESS_RULE, "This category is disabled."),
    PRODUCT_CATEGORY_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "Products in this category can't be listed yet."),
    PRODUCT_ATTRIBUTE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Attribute not found."),
    PRODUCT_ATTRIBUTE_CODE_TAKEN(ErrorCategory.CONFLICT, "An attribute with this code already exists."),
    PRODUCT_BRAND_NOT_FOUND(ErrorCategory.NOT_FOUND, "Brand not found."),
    PRODUCT_BRAND_NAME_TAKEN(ErrorCategory.CONFLICT, "A brand with this name already exists."),
    PRODUCT_FRONTEND_CATEGORY_NOT_FOUND(ErrorCategory.NOT_FOUND, "Frontend category not found."),
    PRODUCT_FRONTEND_CATEGORY_IN_USE(
            ErrorCategory.BUSINESS_RULE, "This category still shows products. Unbind it or delete the products first."),
    PRODUCT_FAMILY_NOT_FOUND(ErrorCategory.NOT_FOUND, "Product family not found."),
    PRODUCT_NOT_FOUND(ErrorCategory.NOT_FOUND, "Product not found."),
    /** 封禁（BLOCKED）商品的买家详情：web-buyer 返回 410（URL 与 SEO 规则）。 */
    PRODUCT_GONE(ErrorCategory.GONE, "This item is no longer available."),
    PRODUCT_GTIN_INVALID(ErrorCategory.INVALID_ARGUMENT, "The GTIN/UPC is not valid."),
    PRODUCT_GTIN_TAKEN(ErrorCategory.CONFLICT, "A product with this GTIN already exists."),
    PRODUCT_VARIANT_DUPLICATED(ErrorCategory.CONFLICT, "This variant already exists in the family."),
    PRODUCT_REQUIRED_ATTRIBUTE_MISSING(ErrorCategory.INVALID_ARGUMENT, "Some required attributes are missing."),
    PRODUCT_SOURCE_PRIORITY(ErrorCategory.FORBIDDEN, "This product is maintained by a higher-priority source."),
    PRODUCT_ILLEGAL_STATE(ErrorCategory.CONFLICT, "This action isn't allowed in the current status."),
    /** 开启“审核须另一人”（sys_config product.review.require-different-reviewer）时提交人审核自己的提交（变更 iteration-5 #778）。 */
    PRODUCT_SELF_REVIEW(ErrorCategory.FORBIDDEN, "A different reviewer must approve this submission."),
    PRODUCT_VERSION_CONFLICT(
            ErrorCategory.CONFLICT, "This item was changed by someone else. Please refresh and try again."),
    PRODUCT_SUBMISSION_NOT_FOUND(ErrorCategory.NOT_FOUND, "Submission not found."),
    PRODUCT_OFFER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Offer not found."),
    PRODUCT_OFFER_SKU_TAKEN(ErrorCategory.CONFLICT, "This seller SKU is already used."),
    PRODUCT_OFFER_DUPLICATED(ErrorCategory.CONFLICT, "You already have an offer for this product in this condition."),
    PRODUCT_OFFER_BANNED(ErrorCategory.FORBIDDEN, "This offer has been suspended and can't be listed."),
    PRODUCT_DELETE_ON_SHELF(ErrorCategory.BUSINESS_RULE, "Take this item off the shelf before deleting it."),
    PRODUCT_DELETE_SUSPENDED(
            ErrorCategory.BUSINESS_RULE, "Suspended items are kept for recall and compliance and can't be deleted."),
    PRODUCT_DELETE_PENDING_REVIEW(
            ErrorCategory.BUSINESS_RULE, "This item is under review. Withdraw or reject the submission first."),
    PRODUCT_DELETE_B2B(ErrorCategory.BUSINESS_RULE, "This product is used by the B2B site and can't be deleted here."),
    PRODUCT_NOT_SUPPORTED_YET(ErrorCategory.BUSINESS_RULE, "This option isn't available yet."),
    /** 按地址转存图片（{@link ImageIngestApi}）的对象前缀不合法或不在公开前缀内（平台 SPI G1b，platform-spi #730）。 */
    PRODUCT_IMAGE_INGEST_INVALID(ErrorCategory.INVALID_ARGUMENT, "The image storage location is not allowed."),
    PRODUCT_WARRANTY_NOT_FOUND(ErrorCategory.NOT_FOUND, "Warranty terms not found."),
    PRODUCT_BRAND_AUTH_NOT_FOUND(ErrorCategory.NOT_FOUND, "Brand authorization not found."),
    PRODUCT_MEDIA_INVALID(ErrorCategory.INVALID_ARGUMENT, "Only JPEG, PNG or WebP images up to 10 MB are supported."),
    PRODUCT_RECALL_NOT_FOUND(ErrorCategory.NOT_FOUND, "Recall not found."),
    /** 定义不允许这次打标（变体见 PRODUCT_TAG_NOT_ALLOWED.*；变更 iteration-5 #351）。 */
    PRODUCT_TAG_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This tag can't be applied here."),
    PRODUCT_RULESET_NOT_FOUND(ErrorCategory.NOT_FOUND, "This rule version does not exist."),
    /** 规则内容不合法（变体见 PRODUCT_RULESET_INVALID.*）。 */
    PRODUCT_RULESET_INVALID(ErrorCategory.INVALID_ARGUMENT, "These rules are not valid."),
    PRODUCT_RULESET_ILLEGAL_STATE(ErrorCategory.CONFLICT, "This rule version can't do that in its current status."),
    /** 发布人不能复核自己提交的版本。 */
    PRODUCT_RULESET_SAME_REVIEWER(ErrorCategory.CONFLICT, "Someone else must review these rules."),
    PRODUCT_INSPECTION_NOT_FOUND(ErrorCategory.NOT_FOUND, "This inspection case does not exist."),
    PRODUCT_INSPECTION_ILLEGAL_STATE(ErrorCategory.CONFLICT, "This inspection case has already been handled."),
    /** 每个实体标签与属性合计不超过 32 个。 */
    PRODUCT_TAG_LIMIT(ErrorCategory.BUSINESS_RULE, "This item already has the maximum number of tags."),
    /** 商品导出导入（中国站 §5.11 第 1 条，C4-1c，cn-#42）。 */
    PRODUCT_TRANSFER_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "This file is not a product export (product-transfer/v1)."),
    PRODUCT_TRANSFER_UNSUPPORTED(ErrorCategory.BUSINESS_RULE, "Only physical products can be exported.");

    private final ErrorCategory category;
    private final String message;

    ProductError(ErrorCategory category, String message) {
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
