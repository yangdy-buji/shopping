package com.yuanyuan.product.api;

import java.util.List;
import java.util.Map;

/**
 * 买家端（web-buyer）：产品详情、前台类目树、商品卡片（商品领域页“服务接口”ProductBuyerApi）。
 * 价格、库存、预计送达、店铺名由 web-buyer 另取（商品模块不依赖 merchant，OfferBrief.shopName 为空，由 web-buyer 填）。
 */
public interface ProductBuyerApi {

    /**
     * 产品详情 + 在售 offers（一期只有一个，不含 gift_only）。不存在抛 PRODUCT_NOT_FOUND（404）；
     * BLOCKED 照常返回（status = BLOCKED，web-buyer 返回 410）；RETIRED 返回并显示已停产。
     */
    ProductDetailView getProductDetail(long productId);

    /** 启用的前台类目树（含绑定的后台叶子类目 id）。 */
    List<FrontendCategoryNode> getFrontendCategoryTree();

    /** 首页楼层、收藏、最近浏览；不存在的 id 不在结果中，顺序与入参一致。 */
    List<ProductCardView> batchGetCards(List<Long> productIds);

    /**
     * @param canonicalUrl /p/{familySlug}-{familyId}（不带变体参数）
     * @param url 本变体 URL：/p/{familySlug}-{familyId}?v={productId}
     */
    record ProductDetailView(
            long productId,
            long familyId,
            long categoryId,
            String title,
            List<MediaView> media,
            String mainImage,
            Long brandId,
            String brandName,
            String gtin,
            String modelNumber,
            ProductType productType,
            List<AttrDisplay> attrs,
            List<VariantAttr> variantAttrs,
            List<VariantOption> siblings,
            Compliance compliance,
            String detailHtml,
            List<String> bulletPoints,
            List<String> inTheBox,
            NetContent netContent,
            String slug,
            String familySlug,
            String canonicalUrl,
            String url,
            ProductStatus status,
            List<OfferBrief> offers) {}

    /** @param fulfillmentDisplay 履约配置中可公开展示的部分（一期为空 Map） */
    record OfferBrief(
            long offerId,
            long sellerId,
            long shopId,
            String shopName,
            ItemCondition condition,
            SaleMode saleMode,
            String fulfillmentType,
            Map<String, Object> fulfillmentDisplay,
            Integer handlingDays,
            ReturnPolicy returnPolicy,
            WarrantyView warranty,
            List<OfferServiceView> services,
            List<ExtAttrOption> extAttrOptions) {}

    /**
     * @param categoryIds 绑定的后台叶子类目
     * @param slug 由名称生成的 URL 片段（买家类目页 /c/{slug}-{id}，切片 4 新增）；名称无可用字符时为 "c"
     */
    record FrontendCategoryNode(
            long frontendCategoryId,
            String name,
            String icon,
            int sort,
            List<Long> categoryIds,
            List<FrontendCategoryNode> children,
            String slug) {}

    /** @param onSale 是否有在售 offer（不含 gift_only）；价格由 web-buyer 从 PriceQueryApi 取 */
    record ProductCardView(
            long productId,
            long familyId,
            String title,
            String mainImage,
            String brandName,
            String url,
            ProductStatus status,
            boolean onSale,
            Long defaultOfferId) {}
}
