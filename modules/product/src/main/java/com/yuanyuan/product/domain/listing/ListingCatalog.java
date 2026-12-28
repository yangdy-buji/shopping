package com.yuanyuan.product.domain.listing;

import com.yuanyuan.common.site.SiteContext;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 发品协议读取的类目、属性模板、品牌与产品库映射（只读快照，由 catalog 子域经端口提供）。 */
public final class ListingCatalog {

    private ListingCatalog() {}

    /** 生鲜类目：中国站可售（门店自提的果蔬，cn-#145），美国站不售。 */
    public static final String PERISHABLE = "PERISHABLE";

    /** 不售品类的唯一判定（发品校验、类目搜索、建款建产品共用）：有 restricted_type 的都不售，只有中国站的生鲜例外。 */
    public static boolean notAllowed(String restrictedType) {
        return restrictedType != null && !(PERISHABLE.equals(restrictedType) && SiteContext.chinaSite());
    }

    /**
     * 类目及其属性模板。
     *
     * @param path 名称路径，如 Electronics &gt; Computer Accessories &gt; Keyboards
     * @param restrictedType AGE / FOOD / PERISHABLE，无限制为空
     * @param complianceFlags 类目合规必填：PROP65、HAZMAT、CHILDREN、BATTERIES
     * @param netContentRequired 是否要求 netContent（单位价格类目）
     * @param attributes 类目模板（仅叶子类目有），按 sort 排序
     * @param hasDefaultReturnPolicy 类目是否配置了默认退货政策；没有时文档须写 offer.returnPolicy（见 {@link #returnPolicyResolvable}）
     */
    public record Category(
            long id,
            String name,
            String path,
            boolean leaf,
            boolean enabled,
            String restrictedType,
            Set<String> complianceFlags,
            boolean netContentRequired,
            List<Attribute> attributes,
            boolean hasDefaultReturnPolicy) {

        public Category {
            complianceFlags = complianceFlags == null ? Set.of() : Set.copyOf(complianceFlags);
            attributes = attributes == null ? List.of() : List.copyOf(attributes);
        }

        /** 未区分默认退货政策的旧构造（视为类目有默认，与原行为一致）。 */
        public Category(
                long id,
                String name,
                String path,
                boolean leaf,
                boolean enabled,
                String restrictedType,
                Set<String> complianceFlags,
                boolean netContentRequired,
                List<Attribute> attributes) {
            this(id, name, path, leaf, enabled, restrictedType, complianceFlags, netContentRequired, attributes, true);
        }

        /**
         * 文档的退货政策能否确定：写了 offer.returnPolicy，或类目有默认。校验器（FIELD_REQUIRED offer.returnPolicy）与提交转换
         * （CatalogListingConverter → OfferService.saveOffer 要求退货政策非空）共用这一判定（变更 iteration-5 #793）。
         */
        public boolean returnPolicyResolvable(ListingDocument.ReturnPolicy documentPolicy) {
            return documentPolicy != null || hasDefaultReturnPolicy;
        }

        public List<Attribute> variantAttributes() {
            return attributes.stream().filter(Attribute::isVariant).toList();
        }

        public List<Attribute> nonVariantAttributes() {
            return attributes.stream().filter(a -> !a.isVariant()).toList();
        }

        public java.util.Optional<Attribute> attribute(String code) {
            return attributes.stream().filter(a -> a.code().equals(code)).findFirst();
        }
    }

    /**
     * 类目模板中的属性。
     *
     * @param code 稳定编码（attribute.code），文档中引用
     * @param type KEY / VARIANT / NORMAL
     * @param inputType SINGLE / MULTI / TEXT / NUMBER
     * @param unit 数值属性的单位（如 BTU、GB），无单位为空
     * @param allowedValues SINGLE / MULTI 的可选值
     */
    public record Attribute(
            String code,
            String name,
            String type,
            String inputType,
            String unit,
            boolean required,
            List<String> allowedValues) {

        public Attribute {
            allowedValues = allowedValues == null ? List.of() : List.copyOf(allowedValues);
        }

        public boolean isVariant() {
            return "VARIANT".equals(type);
        }

        public boolean isEnum() {
            return "SINGLE".equals(inputType) || "MULTI".equals(inputType);
        }
    }

    public record Brand(long id, String name) {}

    /**
     * 类目搜索的相关度档位（越小越相关，-1 为不命中）：0 叶子名与查询词相同（忽略大小写与单复数，fan = Fans）；1 叶子名中有一个词与查询词
     * 相同（Tower Fans）；2 叶子名包含查询词；3 只有路径包含查询词。空查询为 3。
     */
    public static int searchRank(String name, String path, String query) {
        String q = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        if (q.isEmpty()) {
            return 3;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT).trim();
        if (sameWord(n, q)) {
            return 0;
        }
        for (String w : n.split("[^a-z0-9%]+")) {
            if (!w.isEmpty() && sameWord(w, q)) {
                return 1;
            }
        }
        if (n.contains(q)) {
            return 2;
        }
        return path.toLowerCase(java.util.Locale.ROOT).contains(q) ? 3 : -1;
    }

    private static boolean sameWord(String a, String b) {
        return a.equals(b) || a.equals(b + "s") || a.equals(b + "es") || b.equals(a + "s") || b.equals(a + "es");
    }

    /** GTIN 在产品库中的映射；variantAttrs 为属性编码 → 值。 */
    public record GtinMapping(long productId, long familyId, Long brandId, Map<String, String> variantAttrs) {

        public GtinMapping {
            variantAttrs = variantAttrs == null ? Map.of() : Map.copyOf(variantAttrs);
        }
    }

    /** 商家已有的 offer（按 sellerSku）。 */
    public record SkuOwner(long offerId, Long productId, Long familyId) {}
}
