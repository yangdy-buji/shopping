package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * 货源的只读试算（平台 SPI 计划 X2，待定 X2-1；设计变更 platform-spi #617）：智能选品测算到手成本时用，不写任何表、不登记货源。
 * 一律经供应商的首个启用连接（同 {@link SourceCatalogApi#search}）调接入包：
 *
 * <ul>
 *   <li>{@link #product}：目录端口 {@code getProduct}（商品详情、变体、图片）；没有目录端口 {@code SUP_CATALOG_UNSUPPORTED}，暂不可用
 *       {@code SUP_CATALOG_UNAVAILABLE}，不存在或已下架 {@code SUP_SOURCE_PRODUCT_NOT_FOUND}；
 *   <li>{@link #stock}：库存端口 {@code queryStock}（接入包按连接的发货地过滤，如 CJ 只报美国仓）；没有库存端口 {@code SUP_STOCK_UNSUPPORTED}；
 *   <li>{@link #quote}：运费端口 {@code quoteShipping}（包内自有缓存，如 CJ 6 小时）；没有运费端口 {@code SUP_QUOTE_UNSUPPORTED}。
 * </ul>
 *
 * <p>限流、额度用尽、超时、熔断一律 {@code SUP_QUOTE_UNAVAILABLE}（库存、运费）。调用方不要在事务里调用。
 */
public interface SourceQuoteApi {

    /** 变体属性里的尺寸键（长x宽x高，毫米；接入包与核心两边各写一份，同 S5 的约定）。 */
    String VARIANT_DIMS_MM = "dimsMm";

    SourceProductDetail product(long supplierId, String extProductId);

    /** 各变体的可用库存（同一变体多个仓时合计）；接入包没报的变体不在结果里。 */
    List<VariantStock> stock(long supplierId, List<String> extVariantIds);

    /** 一件该变体寄到目的地的物流方式与运费；没有可达方式时返回空表。 */
    List<QuoteOption> quote(long supplierId, String extVariantId, QuoteDestination destination);

    /**
     * 运费试算的目的地（只到州与邮编，不带收件人）。
     *
     * @param country 国家（ISO 3166-1 alpha-2）
     * @param state 州（可空）
     * @param postalCode 邮编（可空；选品用参考邮编，见 sys_config selection.quote.reference-zip）
     */
    record QuoteDestination(String country, String state, String postalCode) {}

    /**
     * @param optionCode 物流方式代码
     * @param cost 一件的运费（USD）
     * @param minDays 最快天数
     * @param maxDays 最慢天数
     */
    record QuoteOption(String optionCode, String name, Money cost, int minDays, int maxDays) {}

    record VariantStock(String extVariantId, long available) {}

    /**
     * @param weightGrams 重量（克，未知为 0）
     * @param dimsMm 尺寸（长x宽x高，毫米；未知为空串）
     * @param cost 货源单价（USD）
     */
    record SourceVariantDetail(
            String extVariantId, String sku, Map<String, String> options, Money cost, int weightGrams, String dimsMm) {}

    record SourceProductDetail(
            long supplierId,
            String extProductId,
            String title,
            String extCategoryId,
            List<URI> images,
            List<SourceVariantDetail> variants) {}
}
