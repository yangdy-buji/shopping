package com.yuanyuan.product.domain.listing;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 解析后的 Listing Markdown（listing-md/v1）：一个款及其全部变体。字段与商品模型对齐（设计“发品文档格式”表），
 * 解析时尽力保留能识别的字段，类型不对的字段为空并由解析器报 FIELD_TYPE；校验器再按类目规范检查。
 *
 * <p>转换端口（ListingConverter）以本模型为输入；compliance 与商品页 Java Compliance 一一对应。
 */
public record ListingDocument(
        String specVersion,
        String categorySpecEtag,
        String externalRef,
        Integer revision,
        Long categoryId,
        String brand,
        String modelNumber,
        List<Variant> variants,
        Map<String, AttrValue> attributes,
        NetContent netContent,
        List<Image> images,
        Compliance compliance,
        ShipRestriction shipRestriction,
        Offer offer,
        List<ServiceOption> serviceOptions,
        boolean publish,
        String title,
        List<String> keyFeatures,
        String description,
        List<SpecRow> specifications,
        List<String> inTheBox,
        List<String> sources) {

    public ListingDocument {
        variants = variants == null ? List.of() : List.copyOf(variants);
        attributes = attributes == null
                ? Map.of()
                : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(attributes));
        images = images == null ? List.of() : List.copyOf(images);
        serviceOptions = serviceOptions == null ? null : List.copyOf(serviceOptions);
        keyFeatures = keyFeatures == null ? List.of() : List.copyOf(keyFeatures);
        specifications = specifications == null ? List.of() : List.copyOf(specifications);
        inTheBox = inTheBox == null ? List.of() : List.copyOf(inTheBox);
        sources = sources == null ? List.of() : List.copyOf(sources);
    }

    /** 替换类目属性（校验器把 Specifications 中能对应属性编码的行并入后生成规范化文档）。 */
    public ListingDocument withAttributes(Map<String, AttrValue> attrs, List<SpecRow> remainingSpecs) {
        return new ListingDocument(
                specVersion,
                categorySpecEtag,
                externalRef,
                revision,
                categoryId,
                brand,
                modelNumber,
                variants,
                attrs,
                netContent,
                images,
                compliance,
                shipRestriction,
                offer,
                serviceOptions,
                publish,
                title,
                keyFeatures,
                description,
                remainingSpecs,
                inTheBox,
                sources);
    }

    /**
     * 一个变体。
     *
     * @param offerId 修改已有商品时带上
     * @param gtin 规范化为 14 位（UPC-A 12 位、EAN-13 补前导 0）；校验位不对时保留原值
     * @param variantAttrs 变体维度：属性编码 → 值
     * @param packageDimsIn 长宽高（英寸）
     */
    public record Variant(
            Long offerId,
            String sellerSku,
            String gtin,
            Map<String, String> variantAttrs,
            BigDecimal weightLb,
            List<BigDecimal> packageDimsIn,
            Integer handlingDays) {

        public Variant {
            variantAttrs = variantAttrs == null
                    ? Map.of()
                    : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(variantAttrs));
            packageDimsIn = packageDimsIn == null ? null : List.copyOf(packageDimsIn);
        }
    }

    /** 类目属性值：SINGLE / TEXT 为单个值，MULTI 为多个值，NUMBER 为 number（可带单位）。 */
    public record AttrValue(List<String> values, BigDecimal number, String unit) {

        public AttrValue {
            values = values == null ? List.of() : List.copyOf(values);
        }

        public static AttrValue text(String v) {
            return new AttrValue(List.of(v), null, null);
        }
    }

    public record NetContent(BigDecimal value, String unit, Integer unitCount) {}

    /**
     * 图片：url 与 uploadId 二选一。
     *
     * @param role MAIN / GALLERY
     * @param source MANUFACTURER / OWN_PHOTO / SUPPLIER_LICENSED / BRAND_PROVIDED
     */
    public record Image(
            String url, String uploadId, String role, List<String> variantSkus, String altText, String source) {

        public Image {
            variantSkus = variantSkus == null ? List.of() : List.copyOf(variantSkus);
        }
    }

    /** 与商品页 Compliance 一一对应（prop65、hazmat、batteries、children、ageRestricted；recallNo 不由商家提交）。 */
    public record Compliance(
            Prop65 prop65, Hazmat hazmat, Batteries batteries, Children children, AgeRestriction ageRestricted) {

        /** @param warningType CANCER / REPRO / BOTH */
        public record Prop65(Boolean required, String warningType, List<String> chemicals) {}

        /** 文档可写 {@code hazmat: NONE} 或 {@code {hazmatClass, unNumber}}；NONE 映射为 hazmat = false。 */
        public record Hazmat(boolean hazmat, String hazmatClass, String unNumber) {}

        /**
         * @param type NONE / LITHIUM_ION / LITHIUM_METAL / ALKALINE
         * @param packing STANDALONE / IN_EQUIPMENT / WITH_EQUIPMENT（文档中 contained: true 等同 IN_EQUIPMENT）
         */
        public record Batteries(String type, String packing, BigDecimal wattHours) {}

        public record Children(Boolean childrenProduct, String cpsiaCertNo, Integer minAgeMonths) {}

        /** 一期不启用，原样保留。 */
        public record AgeRestriction(Integer minAge) {}
    }

    public record ShipRestriction(Set<String> blockedStates, Boolean noPoBox, Boolean noApoFpo) {

        public ShipRestriction {
            blockedStates = blockedStates == null ? Set.of() : Set.copyOf(blockedStates);
        }
    }

    /**
     * offer 段。
     *
     * @param returnPolicy 为空用类目默认
     * @param fulfillmentConfig 服务券 / 数字凭证的履约配置（与管理后台同一字段，履约 VirtualConfig 校验；迭代 5 切片 5A），实物为空
     */
    public record Offer(
            String itemCondition,
            String fulfillmentType,
            List<String> deliveryModes,
            Long freightTemplateId,
            Long warrantyTermsId,
            ReturnPolicy returnPolicy,
            String titleSuffix,
            java.util.Map<String, Object> fulfillmentConfig) {

        public Offer {
            deliveryModes = deliveryModes == null ? List.of() : List.copyOf(deliveryModes);
        }

        /** 追加 fulfillmentConfig 前的构造器（实物不需要履约配置）。 */
        public Offer(
                String itemCondition,
                String fulfillmentType,
                List<String> deliveryModes,
                Long freightTemplateId,
                Long warrantyTermsId,
                ReturnPolicy returnPolicy,
                String titleSuffix) {
            this(
                    itemCondition,
                    fulfillmentType,
                    deliveryModes,
                    freightTemplateId,
                    warrantyTermsId,
                    returnPolicy,
                    titleSuffix,
                    null);
        }
    }

    /** @param exemptReason 中国站不支持七天无理由的法定理由（ReturnExemptReason 的编码，cn-#167） */
    public record ReturnPolicy(
            Boolean returnable, Integer returnDays, Boolean buyerPaysReturnShipping, String exemptReason) {}

    /** @param mode INCLUDED / OPTIONAL */
    /** 搭配服务：没写时为空列表，用 {@link #serviceOptionsDeclared()} 区分“没写”（不动已有绑定）与“写了空列表”（清空）。 */
    @Override
    public List<ServiceOption> serviceOptions() {
        return serviceOptions == null ? List.of() : serviceOptions;
    }

    public boolean serviceOptionsDeclared() {
        return serviceOptions != null;
    }

    public record ServiceOption(Long serviceOfferId, String mode) {}

    /** Specifications 表格的一行；line 为原文行号。 */
    public record SpecRow(String name, String value, int line) {}
}
