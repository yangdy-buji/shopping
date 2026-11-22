package com.yuanyuan.spi.supply;

/**
 * 货源能力（名称写进 {@code ProviderDescriptor.capabilities}，与 {@link SupplyProfile#capabilities()} 相同）。与端口、方法的对应见
 * {@link SupplyProfileValidator} 与 TCK {@code SupplierProviderTck}；小版本只加值不删。
 */
public enum SupplierCapability {
    /** 目录搜索（目录端口）。 */
    CATALOG_SEARCH,
    /** 实时库存查询（库存端口）。 */
    STOCK_QUERY,
    /** 运费试算（运费端口）。 */
    FREIGHT_QUOTE,
    /** 按平台采购单号反查供应商订单（{@link OrderPort#findByExternalRef}）；没有时结果未知只能转人工。 */
    ORDER_LOOKUP_BY_EXTERNAL_REF,
    /** 批量查询订单（{@link OrderPort#getBatch} 原生支持）；没有时平台逐单 {@link OrderPort#get}。 */
    ORDER_BATCH_QUERY,
    /** 付款前可取消（{@link OrderPort#cancel}）。 */
    ORDER_CANCEL_BEFORE_PAYMENT,
    /** 付款后、发货前可取消（{@link OrderPort#cancel}）。 */
    ORDER_CANCEL_AFTER_PAYMENT,
    /** 提交后可改收货地址（{@link OrderPort#updateAddress}）。 */
    ADDRESS_UPDATE_AFTER_SUBMIT,
    /** 供应商可能把一个采购单拆成多个订单（{@link SubmitOutcome.Accepted#refs()} 多个、{@link SupplierEvent.OrderSplit}）。 */
    ORDER_MAY_SPLIT,
    /** 可部分发货（一个订单多个运单）。 */
    PARTIAL_SHIPMENT,
    /** 接受平台自带面单（{@link PurchaseOrderRequest#ownLabel()}）。 */
    BRING_YOUR_OWN_LABEL,
    /** 退款索赔（索赔端口）。 */
    CLAIM_REFUND,
    /** 补发索赔（索赔端口）。 */
    CLAIM_RESHIP,
    /** 退货索赔（索赔端口）。 */
    CLAIM_RETURN,
    /** 查询预付余额（付款端口的 {@link PaymentPort#balance}）。 */
    WALLET_BALANCE,
    /** 余额流水（付款端口的 {@link PaymentPort#statement}；契约 1.1 起，platform-spi #904）：声明了平台才拉流水与资金对账。 */
    WALLET_STATEMENT,
    /** 提供沙箱环境（连接可用 SANDBOX）。 */
    SANDBOX
}
