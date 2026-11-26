package com.yuanyuan.b2b.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** B2B 贸易站错误码（前缀 B2B_）。中英文提示在 common-core 的 i18n 资源里。 */
public enum B2bError implements ErrorCode {
    B2B_NOT_FOUND(ErrorCategory.NOT_FOUND, "The item was not found."),
    /** 乐观锁冲突：别人先改了。 */
    B2B_CONFLICT(ErrorCategory.CONFLICT, "This was changed by someone else. Reload and try again."),
    B2B_SLUG_TAKEN(ErrorCategory.CONFLICT, "This URL name is already used."),
    B2B_REF_TAKEN(ErrorCategory.CONFLICT, "This reference number is already used."),
    /** 首次发布后 slug 锁定（对外链接不能变）。 */
    B2B_SLUG_LOCKED(ErrorCategory.CONFLICT, "The URL name cannot be changed after the first publish."),
    /** 站点旧跳转占用的链接名（站点 contract/reserved-slugs.json）：发出去的页面打不开。 */
    B2B_SLUG_RESERVED(ErrorCategory.CONFLICT, "This URL name is taken by an old link of the site. Choose another one."),
    /** 「同时建产品」的产品库类目不在所选展示类目绑定的叶子类目里。 */
    B2B_CATEGORY_NOT_BOUND(
            ErrorCategory.BUSINESS_RULE,
            "The product category is not linked to the selected display category. Link it on the display category first."),
    B2B_LISTING_NOT_PUBLISHABLE(
            ErrorCategory.BUSINESS_RULE,
            "This listing is not ready to publish. Complete both English and Chinese content."),
    B2B_CATEGORY_IN_USE(ErrorCategory.CONFLICT, "This category still has listings."),
    /** 内容命中违禁词。 */
    B2B_CONTENT_BLOCKED(ErrorCategory.BUSINESS_RULE, "The content contains words that are not allowed."),
    /** 开关 b2b.site-publish 关闭。 */
    B2B_PUBLISH_DISABLED(ErrorCategory.UNAVAILABLE, "Site publishing is turned off."),
    B2B_PUBLISH_RUNNING(ErrorCategory.CONFLICT, "A publish is already running."),
    B2B_AI_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "AI drafting is not available right now."),
    /** 站点接口没配边缘密钥（shop.b2b.edge-keys），web-b2b 的 EdgeKeyFilter 返回。 */
    B2B_EDGE_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "This service is not available right now. Please try again later."),
    /** 人机验证没通过（缺令牌、无效、验证服务不可用）。 */
    B2B_HUMAN_CHECK_FAILED(ErrorCategory.BUSINESS_RULE, "Please complete the verification and try again."),
    /** 风控拒绝，不透露原因。 */
    B2B_SUBMIT_BLOCKED(ErrorCategory.FORBIDDEN, "We could not accept this request. Please contact us by email."),
    /** 邮件链接不存在、用过或过期。 */
    B2B_LINK_INVALID(ErrorCategory.INVALID_ARGUMENT, "This link is no longer valid. Request a new one."),
    /** 接口层按 413 返回（ErrorCategory 没有 413）。 */
    B2B_UPLOAD_TOO_LARGE(ErrorCategory.INVALID_ARGUMENT, "The file is too large."),
    B2B_UPLOAD_TYPE(
            ErrorCategory.INVALID_ARGUMENT,
            "This file type is not accepted. Upload a PDF, PNG, JPEG, WebP, XLSX or DOCX file."),
    /** 上传令牌过期、用过或不存在。 */
    B2B_UPLOAD_INVALID(ErrorCategory.INVALID_ARGUMENT, "An attached file has expired. Please upload it again."),
    /** 当前状态或归属下不能做这个动作（OpportunityActionPolicy）。 */
    B2B_ACTION_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This action is not available for this opportunity right now."),
    /** 转交或分派的人已停用，或没有商机权限。 */
    B2B_STAFF_NOT_ASSIGNABLE(
            ErrorCategory.BUSINESS_RULE, "This staff member is disabled or does not have access to opportunities."),
    /** 联系人已匿名化：不能再发报价、看联系方式。 */
    B2B_CONTACT_ANONYMIZED(ErrorCategory.BUSINESS_RULE, "This contact has been anonymized."),
    /** 同一商机最多一份草稿报价。 */
    B2B_QUOTE_DRAFT_EXISTS(ErrorCategory.CONFLICT, "There is already a draft quotation for this opportunity."),
    /** 报价已发送，锁定。 */
    B2B_QUOTE_LOCKED(
            ErrorCategory.CONFLICT, "This quotation has been sent and can no longer be changed. Create a new version."),
    /** 发送前缺内容，details.fields 为缺的字段。 */
    B2B_QUOTE_INCOMPLETE(ErrorCategory.BUSINESS_RULE, "Complete the quotation before sending it."),
    /** 更正邮箱：新邮箱已是别的联系人的。 */
    B2B_EMAIL_TAKEN(ErrorCategory.CONFLICT, "This email address already belongs to another contact."),
    /** 改公司名：改后与另一家公司同名同邮箱域名（去重键相同）。 */
    B2B_COMPANY_EXISTS(ErrorCategory.CONFLICT, "Another company with the same name and email domain already exists."),
    /** 站点跳转（b2b-#42）：来源或目标不是站内路径。 */
    B2B_REDIRECT_INVALID(
            ErrorCategory.INVALID_ARGUMENT,
            "Both paths must start with a single / and use only visible ASCII characters. The source cannot contain * : ? # or end with .html."),
    /** 指向自己，或与已有跳转成链、成环（站点不接受）。 */
    B2B_REDIRECT_LOOP(
            ErrorCategory.BUSINESS_RULE,
            "A redirect cannot point at itself, at the source of another redirect, or start where another redirect ends."),
    /** 来源是站点上的页面（固定页、已上架商品、站点旧跳转占用的商品页）。 */
    B2B_REDIRECT_SHADOWS_PAGE(
            ErrorCategory.BUSINESS_RULE, "The source path is a page of the site, such as a published product."),
    B2B_REDIRECT_TAKEN(ErrorCategory.CONFLICT, "There is already a redirect for this source path."),
    B2B_REDIRECT_LIMIT(ErrorCategory.BUSINESS_RULE, "The site has reached its maximum number of redirects.");

    private final ErrorCategory category;
    private final String message;

    B2bError(ErrorCategory category, String message) {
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
