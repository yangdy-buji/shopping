package com.yuanyuan.product.application.listing;

import com.yuanyuan.product.domain.listing.ListingCatalog;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 发品协议读取商品主数据的模块内端口（由 catalog / offer 子域实现，协议子域不直接读这些表）。
 * 全部只读、无副作用；实现须是当前已提交的数据（校验在事务外进行）。
 */
public interface ListingCatalogSource {

    /**
     * 类目及其属性模板（叶子类目才有属性）。不存在返回空；已停用的也返回（enabled = false），由校验器报错。
     * 属性按 category_attribute.sort 排序，只含未删除的属性与可选值。
     */
    Optional<ListingCatalog.Category> findCategory(long categoryId);

    /**
     * 按名称（或路径中的名称）搜索启用的叶子类目，按相关度排序，最多 limit 条；query 为空时按 sort 返回前 limit 条。
     * 用于公开接口 categories?query=，返回的 Category 可以不带属性模板。
     */
    List<ListingCatalog.Category> searchLeafCategories(String query, int limit);

    /** 品牌库按名称精确匹配（不区分大小写，去首尾空白）；只返回启用的品牌。未命中返回空（不是错误，转换时按新品牌处理）。 */
    Optional<ListingCatalog.Brand> findBrand(String name);

    /** 产品库中 GTIN（已规范化为 14 位）对应的产品；variantAttrs 用属性编码 → 值。 */
    Optional<ListingCatalog.GtinMapping> findProductByGtin(String gtin14);

    /** 商家按 sellerSku 已有的 offer（任意状态，含表单发品创建的）。 */
    Optional<ListingCatalog.SkuOwner> findOfferBySellerSku(long sellerId, String sellerSku);

    /** 保修条款属于该商家且可用。 */
    boolean warrantyTermsUsable(long sellerId, long warrantyTermsId);

    /** 属于该商家的服务 offer（履约类型 SERVICE_APPOINTMENT；是否在售不限，下架的服务买家端不展示）。 */
    default boolean serviceOfferUsable(long sellerId, long serviceOfferId) {
        return false;
    }

    /** offer 当前状态（DRAFT / ON_SHELF / OFF_SHELF / BANNED），用于提交详情展示；查不到的 id 不在结果中。 */
    Map<Long, String> offerStatuses(Collection<Long> offerIds);
}
