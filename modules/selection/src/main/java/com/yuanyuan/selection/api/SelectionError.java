package com.yuanyuan.selection.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 智能选品错误码（前缀 SEL_；平台 SPI 计划 X1）。 */
public enum SelectionError implements ErrorCode {
    /** 总开关 selection.enabled 关闭：后台只读，不能改配置、不能导入。 */
    SEL_DISABLED(ErrorCategory.UNAVAILABLE, "Product selection is turned off."),
    /** 来源不存在（没有装配这个提供方）。 */
    SEL_SOURCE_NOT_FOUND(ErrorCategory.NOT_FOUND, "The trend source was not found."),
    /** 启用来源时须确认合规等级。 */
    SEL_SOURCE_COMPLIANCE_UNCONFIRMED(
            ErrorCategory.INVALID_ARGUMENT, "Confirm the compliance class before enabling the source."),
    /** 有授权合同的数据服务商须填合同编号与未过期的到期日。 */
    SEL_SOURCE_CONTRACT_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "Enter the contract number and a future expiry date."),
    /** 权重超出范围（0–10）。 */
    SEL_SOURCE_WEIGHT_INVALID(ErrorCategory.INVALID_ARGUMENT, "The weight must be between 0 and 10."),
    /** 配置已被别人修改（版本冲突）。 */
    SEL_SOURCE_VERSION_CONFLICT(
            ErrorCategory.CONFLICT, "The source was changed by someone else. Reload and try again."),
    /** 导入内容为空或没有一行可用。 */
    SEL_IMPORT_INVALID(ErrorCategory.INVALID_ARGUMENT, "No valid rows to import. Each row needs a keyword."),
    /** 导入行数超过上限。 */
    SEL_IMPORT_TOO_LARGE(ErrorCategory.INVALID_ARGUMENT, "Too many rows. Import at most 500 rows at a time."),
    // ---- X3 决策与一键上架 ----
    /** 候选不存在。 */
    SEL_CANDIDATE_NOT_FOUND(ErrorCategory.NOT_FOUND, "The candidate was not found."),
    /** 一键上架开关 selection.listing 关闭：只能观察或驳回。 */
    SEL_LISTING_DISABLED(ErrorCategory.UNAVAILABLE, "List & publish is turned off. You can only watch or reject."),
    /** 决定不是 LIST / WATCH / REJECT。 */
    SEL_DECISION_INVALID(ErrorCategory.INVALID_ARGUMENT, "Choose list, watch or reject."),
    /** 驳回须选原因，选「其他」须写说明。 */
    SEL_REJECT_REASON_REQUIRED(
            ErrorCategory.INVALID_ARGUMENT, "Choose a reject reason. For \"Other\", also enter a note."),
    /** 候选已有进行中的决定（上架中、观察期内或刚驳回）。 */
    SEL_ALREADY_DECIDED(ErrorCategory.CONFLICT, "This candidate already has a decision in progress."),
    /** 候选没通过硬过滤或没有测算，不能上架。 */
    SEL_CANDIDATE_NOT_LISTABLE(
            ErrorCategory.BUSINESS_RULE, "This candidate did not pass the filters and can't be listed."),
    /** 售价下毛利率低于底线。 */
    SEL_MARGIN_BELOW_FLOOR(ErrorCategory.BUSINESS_RULE, "The margin at this price is below the minimum."),
    /** 类目缺失、被禁选或不是可发品的叶子类目。 */
    SEL_CATEGORY_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "Choose a category that is open for listing."),
    /** 库存上限不在 1 到上限之间。 */
    SEL_STOCK_CAP_INVALID(ErrorCategory.INVALID_ARGUMENT, "The stock cap is out of range."),
    /** 当日上架数已到上限。 */
    SEL_LISTING_DAILY_LIMIT(ErrorCategory.BUSINESS_RULE, "The daily limit for new listings has been reached."),
    /** 上架内容不完整（标题、3–7 条卖点、描述、至少一张图片）。 */
    SEL_LISTING_CONTENT_INVALID(
            ErrorCategory.INVALID_ARGUMENT,
            "Enter a title, 3 to 7 key features, a description and at least one image."),
    /** 上架流程不存在。 */
    SEL_LISTING_NOT_FOUND(ErrorCategory.NOT_FOUND, "The listing was not found."),
    /** 流程正在执行。 */
    SEL_LISTING_BUSY(ErrorCategory.CONFLICT, "The listing is running. Try again in a moment."),
    /** 流程已结束，或发品提交已被接受后不能再改内容。 */
    SEL_LISTING_NOT_RETRYABLE(ErrorCategory.CONFLICT, "This listing can't be retried or edited now."),
    /** 步骤失败：文案命中内容红线（改文案后重进）。 */
    SEL_LISTING_CONTENT_BLOCKED(
            ErrorCategory.BUSINESS_RULE, "The listing copy breaks a content rule. Edit it and retry."),
    /** 步骤失败：图片不能用于站内（素材授权）。 */
    SEL_LISTING_ASSET_UNUSABLE(ErrorCategory.BUSINESS_RULE, "An image is not licensed for use on the site."),
    /** 步骤失败：发品协议校验没通过。 */
    SEL_LISTING_VALIDATION_FAILED(
            ErrorCategory.BUSINESS_RULE, "The listing did not pass validation. Fix the issues and retry."),
    /** 步骤失败：发品审核驳回（决定回到候选）。 */
    SEL_LISTING_REVIEW_REJECTED(ErrorCategory.BUSINESS_RULE, "The listing was rejected in review."),
    /** 步骤失败：供应商没有登记虚拟仓，不能绑定。 */
    SEL_LISTING_NO_WAREHOUSE(ErrorCategory.BUSINESS_RULE, "The supplier has no virtual warehouse."),
    /** 步骤失败：改价被护栏拦截或审批驳回。 */
    SEL_LISTING_PRICE_REJECTED(ErrorCategory.BUSINESS_RULE, "The price was rejected by a price guardrail."),
    /** 步骤失败：上架前置条件不满足。 */
    SEL_LISTING_SHELF_BLOCKED(ErrorCategory.BUSINESS_RULE, "The offer can't go on shelf yet."),
    /** 上架后复盘开关 selection.review 关闭（X4）。 */
    SEL_REVIEW_DISABLED(ErrorCategory.UNAVAILABLE, "Post-listing reviews are turned off."),
    /** 复盘卡片不存在。 */
    SEL_REVIEW_NOT_FOUND(ErrorCategory.NOT_FOUND, "The review card was not found."),
    /** 复盘卡片已处理（采纳或不采纳）。 */
    SEL_REVIEW_ALREADY_ACTED(ErrorCategory.CONFLICT, "This review card has already been handled."),
    /** 卡片没有 AI 建议，不能采纳。 */
    SEL_REVIEW_NO_RECOMMENDATION(ErrorCategory.BUSINESS_RULE, "This review card has no AI recommendation to adopt."),
    /** 改标题 / 主图：内容不合法（标题为空或过长、主图不在商品图片里、两者都没改）。 */
    SEL_REVIEW_ADJUST_INVALID(ErrorCategory.INVALID_ARGUMENT, "Enter a new title or choose another product image."),
    /** 改标题 / 主图：本商品近 7 天的次数已达上限。 */
    SEL_REVIEW_ADJUST_LIMIT(
            ErrorCategory.BUSINESS_RULE, "This product's title or image was already changed this week."),
    /** 采纳后执行失败（原因见 details.reasonKey），卡片仍为未处理，可再试。 */
    SEL_REVIEW_ACTION_FAILED(ErrorCategory.BUSINESS_RULE, "The action could not be carried out. Try again later.");

    private final ErrorCategory category;
    private final String message;

    SelectionError(ErrorCategory category, String message) {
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
