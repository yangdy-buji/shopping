package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.merchant.api.MerchantError;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import java.util.List;
import org.springframework.stereotype.Component;

/** 商家可发布的类目：启用中，且不是需要额外资质的（食品、生鲜、限龄由平台自己卖）。 */
@Component
class SellerCategories {

    private final CatalogAdminApi catalog;

    SellerCategories(CatalogAdminApi catalog) {
        this.catalog = catalog;
    }

    record SellerCategoryJson(String categoryId, String name, boolean leaf, List<SellerCategoryJson> children) {}

    List<SellerCategoryJson> tree() {
        return children(catalog.getCategoryTree());
    }

    private static List<SellerCategoryJson> children(List<CategoryNode> in) {
        return in == null
                ? List.of()
                : in.stream()
                        .filter(SellerCategories::open)
                        .map(n -> new SellerCategoryJson(
                                String.valueOf(n.categoryId()), n.name(), n.leaf(), children(n.children())))
                        // 子类目都不能发布的上级不用显示
                        .filter(n -> n.leaf() || !n.children().isEmpty())
                        .toList();
    }

    private static boolean open(CategoryNode n) {
        return "ENABLED".equals(n.status()) && n.restrictedType() == null;
    }

    /** 可发布的末级类目；从根到末级任何一层受限或停用都不行。 */
    CategoryNode require(long categoryId) {
        CategoryNode n = find(catalog.getCategoryTree(), categoryId);
        if (n == null) {
            throw new BizException(MerchantError.MERCHANT_CATEGORY_RESTRICTED);
        }
        return n;
    }

    private static CategoryNode find(List<CategoryNode> in, long id) {
        for (CategoryNode n : in == null ? List.<CategoryNode>of() : in) {
            if (!open(n)) {
                continue;
            }
            CategoryNode hit = n.categoryId() == id ? n : find(n.children(), id);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }
}
