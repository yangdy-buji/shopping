package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;

/**
 * 货源提供方（CJ、1688、美国分销商、人工供应商……）。按业务能力拆成端口：{@link #orders()} 与健康检查必须实现，其余端口没有时返回
 * {@link Optional#empty()}；声明的 {@link SupplierCapability} 必须与提供的端口一致（{@link SupplyProfileValidator}，TCK 校验）。
 *
 * <p>所有端口方法以 {@code CallContext} 为首参：连接、凭证、令牌缓存、预算、按业务身份合并后的参数都从这里取，包不自己读配置与环境变量。
 * 平台不判断「这是不是 CJ」，只按端口与能力说话；用哪家货源、按什么顺序由业务身份 {@code dropship.self.vsmall.2c} 的配置决定。
 *
 * <p>{@link #profile()} 与 {@code descriptor()} 一样是静态声明，不带 {@code CallContext}、不访问外部系统。
 */
@SpiContract(capability = "supply", version = "1.1")
public interface SupplierProvider extends CapabilityProvider {

    /** 货源特有的声明。 */
    SupplyProfile profile();

    /** 下单（必须）。 */
    OrderPort orders();

    /** 目录：类目、搜索、商品详情（{@link SupplierCapability#CATALOG_SEARCH}）。 */
    default Optional<CatalogPort> catalog() {
        return Optional.empty();
    }

    /** 实时库存（{@link SupplierCapability#STOCK_QUERY}）。 */
    default Optional<InventoryPort> inventory() {
        return Optional.empty();
    }

    /** 运费试算（{@link SupplierCapability#FREIGHT_QUOTE}）。 */
    default Optional<QuotePort> quotes() {
        return Optional.empty();
    }

    /**
     * 付款与余额（按单付款或预付余额；{@link SupplierCapability#WALLET_BALANCE}、{@link SupplierCapability#WALLET_STATEMENT} 要求提供）。
     */
    default Optional<PaymentPort> payment() {
        return Optional.empty();
    }

    /** 物流追踪。 */
    default Optional<TrackingPort> tracking() {
        return Optional.empty();
    }

    /** 售后索赔（{@code CLAIM_REFUND} / {@code CLAIM_RESHIP} / {@code CLAIM_RETURN}）。 */
    default Optional<ClaimPort> claims() {
        return Optional.empty();
    }

    /** webhook 验签与解析（{@link SupplyProfile#pushTopics()} 非空时必须提供）。 */
    default Optional<WebhookPort> webhooks() {
        return Optional.empty();
    }
}
