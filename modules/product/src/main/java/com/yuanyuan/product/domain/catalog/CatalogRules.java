package com.yuanyuan.product.domain.catalog;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.VariantAttr;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** 类目与产品库的纯规则：slug、变体键、产品状态迁移、字段来源优先级、类目层级。 */
public final class CatalogRules {

    public static final int MAX_CATEGORY_LEVEL = 3;

    private CatalogRules() {}

    /** URL 片段：小写 ASCII、连字符分隔，最长 120；全为非 ASCII 时用 fallback。 */
    public static String slug(String text, String fallback) {
        String s = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-+|-+$)", "");
        if (s.length() > 120) {
            s = s.substring(0, 120).replaceAll("-+$", "");
        }
        return s.isEmpty() ? fallback : s;
    }

    /** 规范化的变体组合键：按属性 id 排序的 attrId:valueId，用于款内唯一；无变体维度为 "default"。 */
    public static String variantKey(List<VariantAttr> attrs) {
        if (attrs == null || attrs.isEmpty()) {
            return "default";
        }
        return attrs.stream()
                .sorted(Comparator.comparingLong(VariantAttr::attrId))
                .map(a -> a.attrId() + ":" + a.valueId())
                .collect(Collectors.joining("|"));
    }

    public static int childLevel(int parentLevel) {
        int level = parentLevel + 1;
        if (level > MAX_CATEGORY_LEVEL) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_DEPTH);
        }
        return level;
    }

    /** 停产：只能从 ACTIVE（或 DRAFT）停产。 */
    public static ProductStatus retire(ProductStatus from) {
        if (from != ProductStatus.ACTIVE && from != ProductStatus.DRAFT) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
        return ProductStatus.RETIRED;
    }

    /** 封禁：除已封禁外都可封禁。 */
    public static ProductStatus block(ProductStatus from) {
        if (from == ProductStatus.BLOCKED) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
        return ProductStatus.BLOCKED;
    }

    /** 编辑：停产与封禁的产品不能再编辑内容。 */
    public static void requireEditable(ProductStatus status) {
        if (status == ProductStatus.RETIRED || status == ProductStatus.BLOCKED) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
    }

    /** 低优先级来源不能覆盖高优先级来源维护的产品（BRAND > PLATFORM > SELLER；一期按产品整体判定）。 */
    public static void requireCanOverwrite(DataSource existing, DataSource incoming) {
        if (rank(incoming) < rank(existing)) {
            throw new BizException(ProductError.PRODUCT_SOURCE_PRIORITY);
        }
    }

    private static int rank(DataSource s) {
        return switch (s) {
            case BRAND -> 3;
            case PLATFORM -> 2;
            case SELLER -> 1;
        };
    }
}
