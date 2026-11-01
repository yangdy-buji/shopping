package com.yuanyuan.product.api;

import com.yuanyuan.common.CursorPage;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 内部模块调用：下单快照、按产品取在售 offer、搜索索引回查（商品领域页“服务接口”OfferInternalApi）。 */
public interface OfferInternalApi {

    /** 交易、营销、售后、履约用：offer 与产品的下单快照（最多 200 个；未绑定产品与不存在的 offer 不在结果中）。 */
    List<OfferSnapshotView> batchGetOfferSnapshot(List<Long> offerIds);

    /** 产品下的在售 offer（含 gift_only，调用方按 giftOnly 过滤）。 */
    List<OfferSnapshotView> listOnShelfOffersByProduct(long productId);

    /** 搜索回查：产品、款、类目路径、品牌、属性、前台类目与在售 offers；不存在抛 PRODUCT_NOT_FOUND。 */
    ProductIndexView getProductForIndex(long productId);

    /**
     * 全量重建索引：按 id 升序返回 ACTIVE 产品 id。CursorPage 用 common 的实现，nextCursor 为最后一个 id 的十进制字符串，
     * 无下一页为 null（设计为 CursorPage&lt;Long&gt;(items, Long nextCursor)）。
     */
    CursorPage<Long> listIndexableProductIds(Long afterId, int size);

    /**
     * 下单快照：交易写入订单行，售后、履约、营销复用。
     *
     * @param shipRestriction 已合并类目默认（产品为空时取类目）
     * @param tags 生效标签（一期不启用，恒为空）
     * @param propagatedAttrs 传播到购物车与订单行的商品参数（一期不启用，恒为空）
     */
    record OfferSnapshotView(
            long offerId,
            long productId,
            long familyId,
            long categoryId,
            long sellerId,
            long shopId,
            String sellerSku,
            String title,
            String titleSuffix,
            String image,
            List<VariantAttr> variantAttrs,
            ProductType productType,
            String gtin,
            ItemCondition condition,
            SaleMode saleMode,
            BillingMode billingMode,
            String fulfillmentType,
            Map<String, Object> fulfillmentConfig,
            List<String> deliveryModes,
            String taxCode,
            Long freightTemplateId,
            BigDecimal weightLb,
            Integer handlingDays,
            ReturnPolicy returnPolicy,
            WarrantyView warranty,
            boolean giftOnly,
            ServiceSpec serviceSpec,
            List<OfferServiceView> services,
            Compliance compliance,
            ShipRestriction shipRestriction,
            Map<String, Object> tags,
            List<ExtAttrOption> extAttrOptions,
            long capFlags,
            Map<String, String> propagatedAttrs,
            OfferStatus offerStatus,
            ProductStatus productStatus,
            int offerVersion,
            int productVersion) {}

    /**
     * 搜索文档来源（按产品；搜索按 familyId 折叠）。
     *
     * @param categoryPathIds 后台类目路径（根到叶）
     * @param frontendCategoryIds 绑定了该叶子类目的前台类目
     * @param offers 在售 offers（含 gift_only，搜索按 giftOnly 排除）
     */
    record ProductIndexView(
            long productId,
            long familyId,
            String familyName,
            String familySlug,
            long categoryId,
            List<Long> categoryPathIds,
            List<String> categoryPathNames,
            List<Long> frontendCategoryIds,
            Long brandId,
            String brandName,
            ProductType productType,
            String title,
            String gtin,
            String modelNumber,
            String mainImage,
            String slug,
            String url,
            List<VariantAttr> variantAttrs,
            List<AttrDisplay> attrs,
            List<String> bulletPoints,
            ProductStatus status,
            int version,
            Instant createdAt,
            Instant updatedAt,
            List<OfferSnapshotView> offers) {}
}
