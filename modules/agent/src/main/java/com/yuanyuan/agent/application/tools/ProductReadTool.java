package com.yuanyuan.agent.application.tools;

import com.yuanyuan.agent.api.ReadTool;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.spi.BizContext;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * {@code products.get}：经 product {@link ProductBuyerApi#getProductDetail}（标题、类目、品牌、GTIN、状态、在售 offer）与
 * {@link PriceQueryApi#getProductPriceSummaries}（起价，ProductBuyerApi 不带价格）（平台 SPI 计划 N3 步骤 2）。只读买家可见的信息，不给详情 HTML。
 */
@Component
class ProductReadTool implements ReadTool<ProductReadTool.Query, ProductReadTool.Output> {

    private final ProductBuyerApi products;
    private final PriceQueryApi prices;

    ProductReadTool(ProductBuyerApi products, PriceQueryApi prices) {
        this.products = products;
        this.prices = prices;
    }

    record Query(Long productId) {}

    record Offer(
            long offerId, String condition, String fulfillmentType, Integer handlingDays, boolean addToCartDenied) {}

    record Output(
            long productId,
            long familyId,
            long categoryId,
            String title,
            Long brandId,
            String brandName,
            String gtin,
            String modelNumber,
            String status,
            List<String> bulletPoints,
            ToolViews.Amount minPrice,
            ToolViews.Amount maxPrice,
            int offerCount,
            List<Offer> offers,
            String url) {}

    @Override
    public String name() {
        return "products.get";
    }

    @Override
    public String description() {
        return "Get one product by id: title, category, brand, GTIN, status, price range and offers.";
    }

    @Override
    public String inputSchema() {
        return """
                {"type":"object","properties":{"productId":{"type":"integer"}},"required":["productId"],"additionalProperties":false}""";
    }

    @Override
    public Class<Query> queryType() {
        return Query.class;
    }

    @Override
    public Output run(Query q, BizContext biz) {
        if (q.productId() == null || q.productId() <= 0) {
            throw new com.yuanyuan.common.BizException(com.yuanyuan.agent.api.AgentError.AGT_TOOL_INVALID_INPUT);
        }
        ProductBuyerApi.ProductDetailView d = products.getProductDetail(q.productId());
        PriceQueryApi.ProductPriceSummaryView price =
                prices.getProductPriceSummaries(List.of(d.productId())).get(d.productId());
        return new Output(
                d.productId(),
                d.familyId(),
                d.categoryId(),
                d.title(),
                d.brandId(),
                d.brandName(),
                d.gtin(),
                d.modelNumber(),
                d.status() == null ? null : d.status().name(),
                d.bulletPoints() == null ? List.of() : d.bulletPoints(),
                price == null ? null : ToolViews.amount(price.minPrice()),
                price == null ? null : ToolViews.amount(price.maxPrice()),
                price == null ? 0 : price.offerCount(),
                d.offers() == null
                        ? List.of()
                        : d.offers().stream()
                                .map(o -> new Offer(
                                        o.offerId(),
                                        o.condition() == null
                                                ? null
                                                : o.condition().name(),
                                        o.fulfillmentType() == null
                                                ? null
                                                : o.fulfillmentType().name(),
                                        o.handlingDays(),
                                        o.addToCartDenied()))
                                .toList(),
                d.url());
    }
}
