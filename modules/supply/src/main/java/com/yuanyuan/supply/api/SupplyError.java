package com.yuanyuan.supply.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 供应链错误码（前缀 SUP_；平台 SPI 计划 S3）。资源 key 与码同名（messages.properties、messages_zh_CN.properties）。 */
public enum SupplyError implements ErrorCode {
    /** 供应链未开通（总开关 supply.enabled 关闭）。 */
    SUP_DISABLED(ErrorCategory.BUSINESS_RULE, "Supply chain integration is not enabled."),
    /** 参数不合法。 */
    SUP_INVALID_ARGUMENT(ErrorCategory.INVALID_ARGUMENT, "The request is invalid."),
    /** 版本冲突（条件更新影响 0 行）。 */
    SUP_CONCURRENT_UPDATE(ErrorCategory.CONFLICT, "The record was changed by someone else. Refresh and try again."),
    SUP_SUPPLIER_NOT_FOUND(ErrorCategory.NOT_FOUND, "The supplier was not found."),
    SUP_SUPPLIER_CODE_DUPLICATE(ErrorCategory.CONFLICT, "A supplier with this code already exists."),
    SUP_CONNECTION_NOT_FOUND(ErrorCategory.NOT_FOUND, "The supplier connection was not found."),
    SUP_CONNECTION_DUPLICATE(ErrorCategory.CONFLICT, "This connection is already registered."),
    /** 连接 id 没有在运行时连接登记（shop.biz.connections）里，或属于别的提供方。 */
    SUP_CONNECTION_NOT_REGISTERED(
            ErrorCategory.INVALID_ARGUMENT, "The connection is not configured for this supplier's provider."),
    /** 提供方没有加载，或能力声明与端口不一致（SupplyProfileValidator）。 */
    SUP_PROVIDER_INVALID(ErrorCategory.BUSINESS_RULE, "The supplier provider is unavailable or misconfigured."),
    SUP_SOURCE_PRODUCT_NOT_FOUND(ErrorCategory.NOT_FOUND, "The source product was not found."),
    SUP_SOURCE_VARIANT_NOT_FOUND(ErrorCategory.NOT_FOUND, "The source variant was not found."),
    /** 选品状态不允许该操作（只有候选可以通过或驳回）。 */
    SUP_CURATION_STATUS(ErrorCategory.CONFLICT, "The source product is not awaiting review."),
    SUP_BINDING_NOT_FOUND(ErrorCategory.NOT_FOUND, "The binding was not found."),
    /** 绑定的虚拟仓与供应商的虚拟仓不一致。 */
    SUP_BINDING_WAREHOUSE(ErrorCategory.BUSINESS_RULE, "The binding must use the supplier's warehouse."),
    /** 发货单的行没有可用货源（没有覆盖全部行的绑定）。 */
    SUP_NO_SOURCE(ErrorCategory.BUSINESS_RULE, "No available source for this shipment."),
    SUP_PO_NOT_FOUND(ErrorCategory.NOT_FOUND, "The purchase order was not found."),
    SUP_PO_ILLEGAL_TRANSITION(ErrorCategory.CONFLICT, "The purchase order cannot change to this status."),
    /** Webhook 入口：供应链未开通或连接不存在（返回 404，不暴露原因）。 */
    SUP_WEBHOOK_NOT_FOUND(ErrorCategory.NOT_FOUND, "Not found."),
    /** Webhook 验签失败（返回 401，不落收件箱）。 */
    SUP_WEBHOOK_SIGNATURE_INVALID(ErrorCategory.UNAUTHENTICATED, "The webhook signature is invalid."),
    /** Webhook 验签暂时做不了（接入包不可用、超时），供应商稍后重投。 */
    SUP_WEBHOOK_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "The webhook cannot be processed right now."),
    /** 供应商没有目录端口（没声明 CATALOG_SEARCH）或暂不可用。 */
    SUP_CATALOG_UNSUPPORTED(ErrorCategory.BUSINESS_RULE, "This supplier does not support catalog search."),
    /** 目录接口暂时不可用（限流、额度用尽、超时），稍后再试。 */
    SUP_CATALOG_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "The supplier catalog is unavailable right now. Try again later."),
    SUP_EXCEPTION_NOT_FOUND(ErrorCategory.NOT_FOUND, "The supply exception was not found."),
    /** 工单状态不允许该操作（已处理或被别人认领）。 */
    SUP_EXCEPTION_STATUS(ErrorCategory.CONFLICT, "The supply exception cannot be handled in its current status."),
    /** 人工采购单录入未开通（开关 supply.manual 关闭；平台 SPI 计划 S4）。 */
    SUP_MANUAL_DISABLED(ErrorCategory.BUSINESS_RULE, "Manual purchase order entry is not enabled."),
    /** 人工采购单当前状态不允许该录入（如未受理就录运单号、已受理后再拒单、接单时供应商订单号与已录入的不同）。 */
    SUP_MANUAL_STATUS(ErrorCategory.CONFLICT, "The purchase order cannot be updated in its current status."),
    /** 供应商没有库存端口（没声明 STOCK_QUERY；平台 SPI 计划 X2，SourceQuoteApi）。 */
    SUP_STOCK_UNSUPPORTED(ErrorCategory.BUSINESS_RULE, "This supplier does not support stock queries."),
    /** 供应商没有运费端口（没声明 FREIGHT_QUOTE；平台 SPI 计划 X2，SourceQuoteApi）。 */
    SUP_QUOTE_UNSUPPORTED(ErrorCategory.BUSINESS_RULE, "This supplier does not support freight quotes."),
    /** 库存或运费试算暂时不可用（限流、额度用尽、超时、熔断），稍后再试。 */
    SUP_QUOTE_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "The supplier quote is unavailable right now. Try again later."),
    // ---- 平台 SPI S9 索赔与资金对账（platform-spi #905–#908） ----
    SUP_CLAIM_DISABLED(ErrorCategory.BUSINESS_RULE, "Supplier claims are not enabled."),
    SUP_CLAIM_NOT_FOUND(ErrorCategory.NOT_FOUND, "The supplier claim was not found."),
    SUP_CLAIM_STATUS(ErrorCategory.CONFLICT, "The claim's current status does not allow this action."),
    SUP_CLAIM_UNSUPPORTED(
            ErrorCategory.BUSINESS_RULE,
            "This supplier does not accept claims through the integration. Record the result offline."),
    SUP_CLAIM_AMOUNT_EXCEEDS(
            ErrorCategory.BUSINESS_RULE, "The claim amount exceeds what can be claimed for these lines."),
    SUP_CLAIM_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "The supplier claim service is unavailable right now. Try again later."),
    SUP_RECON_DIFF_NOT_FOUND(ErrorCategory.NOT_FOUND, "The reconciliation difference was not found."),
    SUP_RECON_DIFF_STATUS(ErrorCategory.CONFLICT, "The reconciliation difference is already closed.");

    private final ErrorCategory category;
    private final String message;

    SupplyError(ErrorCategory category, String message) {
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
