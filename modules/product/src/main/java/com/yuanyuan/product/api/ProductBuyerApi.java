package com.yuanyuan.product.api;

import com.yuanyuan.common.model.FulfillmentType;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    /**
     * 按款取详情（详情页 URL /p/{familySlug}-{familyId}?v={productId}）。productId 属于该款时取该变体，否则取默认变体：
     * 第一个有在售 offer 的 ACTIVE 变体 → 第一个 ACTIVE → 第一个 RETIRED → 第一个 BLOCKED（买家端据此返回 410）。
     * 款不存在、没有对买家可见的变体（DRAFT 不可见），或款只给 B2B 贸易站用（带标签 plat.b2b 且款下没有任何 offer，b2b-#4）抛 PRODUCT_FAMILY_NOT_FOUND；requested 为空或不属于该款时
     * {@link FamilyDetailView#requestedMatched()} 为 false（买家端据此 301 到规范地址）。
     */
    default FamilyDetailView getFamilyDetail(long familyId, Long productId) {
        return getFamilyDetail(familyId, productId, Set.of());
    }

    /**
     * 同上，按受众过滤（ExtAudience，变更 iteration-5 #1056）：当前用户不能看的变体与 offer 不返回，全部不能看时与款不存在一样抛
     * PRODUCT_FAMILY_NOT_FOUND，不透露有这个商品。
     *
     * @param viewerTags 当前用户的会员标（UserTagApi.activeCodes），未登录为空集
     */
    FamilyDetailView getFamilyDetail(long familyId, Long productId, Set<String> viewerTags);

    /** 这些产品里当前用户不能看的（判定同 {@link #getFamilyDetail(long, Long, Set)}）；收藏、最近浏览、到货通知、发帖引用等列表用它过滤。 */
    Set<Long> hiddenProducts(Collection<Long> productIds, Set<String> viewerTags);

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
            List<VariantDimension> variantDimensions,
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

    /**
     * @param requestedMatched 请求的 productId 属于该款且对买家可见
     * @param testProduct 带测试标 plat.test：只有测试用户能看到，页面要标明是测试商品
     */
    record FamilyDetailView(ProductDetailView detail, boolean requestedMatched, boolean testProduct) {
        public FamilyDetailView(ProductDetailView detail, boolean requestedMatched) {
            this(detail, requestedMatched, false);
        }
    }

    /** 变体维度（款的 variant_attr_ids，按款定义顺序），供详情页按维度展示选择器。 */
    record VariantDimension(long attrId, String name) {}

    /**
     * @param fulfillmentDisplay 履约配置中可公开展示的部分（一期为空 Map）
     * @param priceHidden cap_flags 位 3（隐藏价格）：买家端不输出价格（含 JSON-LD）
     * @param addToCartDenied cap_flags 位 1（不可加购）
     * @param pickupOnly 只能到店自提（生鲜类目，cn-#147）
     */
    record OfferBrief(
            long offerId,
            long sellerId,
            long shopId,
            String shopName,
            ItemCondition condition,
            SaleMode saleMode,
            FulfillmentType fulfillmentType,
            Map<String, Object> fulfillmentDisplay,
            Integer handlingDays,
            ReturnPolicy returnPolicy,
            WarrantyView warranty,
            List<OfferServiceView> services,
            List<ExtAttrOption> extAttrOptions,
            boolean priceHidden,
            boolean addToCartDenied,
            boolean pickupOnly) {}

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

    /**
     * @param onSale 是否有在售 offer（不含 gift_only）；价格由 web-buyer 从 PriceQueryApi 取
     * @param priceHidden 默认 offer 的 cap_flags 位 3：买家端不输出价格（切片 U1 收藏与最近浏览）
     */
    record ProductCardView(
            long productId,
            long familyId,
            String title,
            String mainImage,
            String brandName,
            String url,
            ProductStatus status,
            boolean onSale,
            Long defaultOfferId,
            boolean priceHidden) {}
}
