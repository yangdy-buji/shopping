package com.yuanyuan.web.buyer.product;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.ReturnExemptReason;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.api.WarrantyView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 买家商品详情（商品领域页“URL 与 SEO”“详情页”；买家端页面清单 #4）。id 一律字符串（雪花 id 超出 JavaScript 安全整数），
 * 金额为 {amount: 字符串, currency}。
 *
 * @param availability IN_STOCK（任一 offer 可购买）/ OUT_OF_STOCK（全部下架、无货或无有效价）/ DISCONTINUED（产品停产）
 * @param canonicalUrl 款页 /p/{familySlug}-{familyId}，不带变体参数
 * @param url 本变体 /p/{familySlug}-{familyId}?v={productId}
 * @param breadcrumbs 前台类目路径（一级类目 → 商品所在类目，变更 iteration-5 #810）；商品的后台类目没有绑定前台类目时为空
 * @param testProduct 测试商品（标签 plat.test）：只有测试用户能打开，页面标明“测试商品”（变更 iteration-5 #1056）
 * @param similar 同类推荐（只在停产时给出：同一后台类目下有货的其他款，最多 4 个；搜索不可用时为空）
 */
public record ProductPageView(
        String productId,
        String familyId,
        String title,
        String slug,
        String familySlug,
        String canonicalUrl,
        String url,
        String status,
        String availability,
        String brandName,
        String gtin,
        String modelNumber,
        String productType,
        String mainImage,
        List<Media> media,
        List<Attr> attrs,
        List<String> bulletPoints,
        List<String> inTheBox,
        String detailHtml,
        Prop65 prop65,
        List<Dimension> variantDimensions,
        List<VariantValue> variantAttrs,
        List<Sibling> siblings,
        List<Offer> offers,
        List<SimilarItem> similar,
        List<CategoryCrumb> breadcrumbs,
        boolean testProduct) {

    /** 同类推荐卡片（与列表卡片同口径：索引价格与划线价；priceHidden 时不给价格）。 */
    /** 面包屑的一级：链接 /c/{slug}-{id}。 */
    public record CategoryCrumb(String id, String name, String slug) {}

    public record SimilarItem(
            String productId,
            String familyId,
            String title,
            String mainImage,
            String brandName,
            String url,
            MoneyView minPrice,
            MoneyView minStrikePrice,
            boolean priceHidden) {}

    public record Media(String mediaType, String url, String altText) {}

    /** number 为数值属性（字符串，避免精度问题）。 */
    public record Attr(String code, String name, String unit, List<String> values, String number) {}

    /** Prop 65 警示（只在 required 时输出）；warningType = CANCER / REPRO / BOTH。 */
    public record Prop65(String warningType, List<String> chemicals) {
        static Prop65 of(Compliance c) {
            if (c == null || c.prop65() == null || !c.prop65().required()) {
                return null;
            }
            return new Prop65(
                    c.prop65().warningType(),
                    c.prop65().chemicals() == null ? List.of() : c.prop65().chemicals());
        }
    }

    public record Dimension(String attrId, String name) {}

    public record VariantValue(String attrId, String valueId, String value) {
        static VariantValue of(VariantAttr v) {
            return new VariantValue(String.valueOf(v.attrId()), String.valueOf(v.valueId()), v.value());
        }
    }

    /** 同款其他变体（不含封禁）；onSale = 有在售 offer。 */
    /**
     * @param onSale 有在售 offer
     * @param sellable 可加购（与加购同一判定 CartApi.sellableProducts：状态、有效价、可售量等），在售但不可售时规格选择器标 “Out of stock”；
     *     不暴露库存数量（变更 iteration-5 #738，UAT E26）
     */
    public record Sibling(
            String productId,
            String title,
            List<VariantValue> variantAttrs,
            String url,
            String status,
            boolean onSale,
            boolean sellable) {}

    /**
     * @param price 有效价；隐藏价格（cap_flags 位 3）或无有效价时为空
     * @param inStock 实物看库存可售标志；非实物（券、凭证、服务）恒为 true
     * @param purchasable 有有效价、有货且未被能力判定禁止加购
     * @param virtualTerms 服务券 / 数字凭证的购买前条款（总次数、有效期、门店范围、退款策略；凭证查看后不可无理由退），实物为空
     *     （迭代 5 切片 5A）
     * @param pickupOnly 只能到店自提，不能走快递（生鲜，cn-#147）
     * @param selfOperated 平台自营；中国站页面标“自营”（iteration-5 #1073）
     */
    public record Offer(
            String offerId,
            String sellerId,
            String shopId,
            String shopName,
            String condition,
            FulfillmentType fulfillmentType,
            Integer handlingDays,
            Returns returnPolicy,
            Warranty warranty,
            boolean priceHidden,
            Price price,
            boolean inStock,
            boolean purchasable,
            Map<String, Object> virtualTerms,
            List<AttrChoice> attrChoices,
            boolean pickupOnly,
            @Schema(nullable = true) SellerInfo seller,
            boolean selfOperated) {}

    /**
     * 第三方商家的公示信息（iteration-5 #1069）；自营商品没有。
     *
     * @param homeAddress 商家在住宅经营，只公示省州与国家
     * @param registrationNo 统一社会信用代码；美国站为空
     * @param licenseUrl 查看营业执照的地址；美国站为空（#1073）
     */
    public record SellerInfo(
            String shopName,
            String legalName,
            String address,
            boolean homeAddress,
            String phone,
            String email,
            @Schema(nullable = true) String registrationNo,
            @Schema(nullable = true) String licenseUrl) {

        static SellerInfo of(SellerOnboardingApi.SellerDisclosure d, String licenseUrl) {
            return new SellerInfo(
                    d.shopName(),
                    d.legalName(),
                    d.address(),
                    d.homeAddress(),
                    d.phone(),
                    d.email(),
                    d.registrationNo(),
                    licenseUrl);
        }
    }

    /** 买家可选属性（如礼品装箱单，专题“模型扩展与打标”）：加购时带上选中值，不收费。 */
    public record AttrChoice(String code, String label, boolean required, List<AttrChoiceValue> values) {}

    public record AttrChoiceValue(String value, String label) {}

    /**
     * @param qualityHours 生鲜：签收或自提后多少小时内可按质量问题申请仅退款（cn-#145）；不是生鲜为空
     * @param exemptReason 中国站不支持七天无理由的法定理由（cn-#167）；支持退货时为空，存量商品没写理由也为空
     */
    public record Returns(
            boolean returnable,
            int returnDays,
            boolean buyerPaysReturnShipping,
            Integer qualityHours,
            ReturnExemptReason exemptReason) {
        static Returns of(ReturnPolicy r) {
            return r == null
                    ? null
                    : new Returns(
                            r.returnable(),
                            r.returnDays(),
                            r.buyerPaysReturnShipping(),
                            r.qualityHours(),
                            r.exemptReason());
        }
    }

    public record Warranty(String name, int durationDays, String coverage) {
        static Warranty of(WarrantyView w) {
            return w == null ? null : new Warranty(w.name(), w.durationDays(), w.coverage());
        }
    }

    /**
     * 有效价（价格模型“有效价格的计算”“划线价规则”）。
     *
     * @param source LIST（标准价）/ SALE（限时价）
     * @param strikePrice 划线价，只在价格模块判定有效时出现（必须高于有效单价）
     * @param strikeType WAS_PRICE（前台标注 Was）/ MSRP / NONE
     * @param saleEndsAt 限时价截止（UTC），只在 source = SALE 时有值
     */
    public record Price(
            MoneyView unitPrice,
            MoneyView regularPrice,
            String source,
            MoneyView strikePrice,
            String strikeType,
            Instant saleEndsAt,
            String priceVersion) {}

    public record MoneyView(String amount, String currency) {
        static MoneyView of(Money m) {
            return m == null
                    ? null
                    : new MoneyView(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /**
     * 详情页路由判定（buyer-web 的 proxy 用，不含价格与库存）：slug 不匹配或变体参数无效时 301 到 {@code url}（或
     * {@code canonicalUrl}），BLOCKED 返回 410。
     *
     * @param requestedMatched 请求的变体参数属于该款且对买家可见
     * @param testProduct 测试商品（只有带测试标的会员能看到）：页面不能进任何公共缓存
     */
    public record Route(
            String familyId,
            String familySlug,
            String productId,
            String status,
            boolean requestedMatched,
            String canonicalUrl,
            String url,
            boolean testProduct) {}
}
