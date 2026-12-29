package com.yuanyuan.invoice.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 电子发票错误码（前缀 INVOICE_）。中英文提示在 common-core 的 i18n 资源里。 */
public enum InvoiceError implements ErrorCode {
    /** 本站点不开电子发票（shop.invoice.enabled 关闭）。 */
    INVOICE_DISABLED(ErrorCategory.NOT_FOUND, "Invoices are not available on this site."),
    /** 子单不存在或不属于当前买家（越权同样 404）。 */
    INVOICE_ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "The order was not found."),
    /** 子单未付款或已关闭。 */
    INVOICE_ORDER_NOT_ELIGIBLE(ErrorCategory.BUSINESS_RULE, "An invoice can't be requested for this order."),
    /** 抬头不合法（名称、税号、手机、邮箱）。 */
    INVOICE_TITLE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Check the invoice title and tax number."),
    /** 正在开具或红冲，不能改抬头。 */
    INVOICE_BUSY(ErrorCategory.CONFLICT, "The invoice is being issued. Try again later."),
    /** 开具后已改过一次抬头。 */
    INVOICE_TITLE_CHANGE_LIMIT(ErrorCategory.BUSINESS_RULE, "The invoice title can only be changed once after issue."),
    /** 开票申请或记录不存在。 */
    INVOICE_NOT_FOUND(ErrorCategory.NOT_FOUND, "The invoice was not found."),
    /** 只有待人工处理（FAILED）的申请能重试。 */
    INVOICE_NOT_RETRYABLE(ErrorCategory.CONFLICT, "Only failed invoices can be retried."),
    /** 只有待人工红冲的红票记录能回填。 */
    INVOICE_NOT_MANUAL_RED(ErrorCategory.CONFLICT, "This record is not waiting for a manual reversal."),
    /** 回填的红票号码不合法。 */
    INVOICE_RED_NO_INVALID(ErrorCategory.INVALID_ARGUMENT, "Enter the red invoice number issued by the provider."),
    /** 商家开票时，待开记录已被新的替换（退款或改了抬头）或已处理。 */
    INVOICE_SELLER_TASK_CHANGED(
            ErrorCategory.CONFLICT, "The amount or invoice title has changed. Refresh and use the latest details."),
    /** 商家填写的发票号码不合法。 */
    INVOICE_NO_INVALID(ErrorCategory.INVALID_ARGUMENT, "Enter a valid invoice number."),
    /** 商家没有上传发票文件，或文件不是本商家上传的 PDF。 */
    INVOICE_FILE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Upload the invoice as a PDF file.");

    private final ErrorCategory category;
    private final String message;

    InvoiceError(ErrorCategory category, String message) {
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
