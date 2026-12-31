package com.yuanyuan.product.domain.offer;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.fulfillment.api.VirtualConfig;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.product.domain.offer.ext.NotSellablePublishCheck;
import com.yuanyuan.product.domain.offer.ext.OfferPublishCheckExt;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 上架前置条件的唯一判定（商品领域页“状态”：产品 ACTIVE、内容审核 APPROVED、有有效价格、实物可售量 &gt; 0、
 * 履约与售后配置完整、未被锁定、能力判定未拒绝）。编辑页展示原因、手动上架、publish_intent 自动上架都调用这里。
 */
public final class OfferShelfPolicy {

    /** 一期支持的履约类型；ON_SITE_SERVICE（独立上门服务）二期，SERVICE_APPOINTMENT 只能作为附属服务挂在主商品下（迭代 6）。 */
    public static final Set<FulfillmentType> PHASE1_FULFILLMENT = EnumSet.allOf(FulfillmentType.class);

    private static final ExtensionExecutor STANDARD_EXTENSIONS = ExtensionExecutor.of(new NotSellablePublishCheck());

    private OfferShelfPolicy() {}

    /**
     * 判定所需的事实（由应用层从 offer、产品、PriceQueryApi、StockQueryApi 汇总）。
     *
     * @param productStatus 未绑定产品（待审核）时为空
     * @param hasEffectivePrice 未绑定产品时为 false（不能设价）
     * @param inStock 实物 offer 的库存可售标志；非实物为空
     * @param productWeightLb 实物需要标准毛重（运费与面单计算）
     * @param freightTemplateAvailable 实物：offer 指定的模板启用且配送方一致，或该卖家该配送方有启用的默认模板（iteration-4 #337）；
     *     非实物或未取到（履约查询失败）为空，不阻断
     * @param taxRateConfigured 价内含税站点（中国站 cn-#37）：产品的税码（产品覆盖类目）在税率表里有税率；不是价内含税站点或未绑定产品时为空，不阻断
     * @param perishable 产品类目是生鲜（cn-#145）：退货政策必须是生鲜口径（不可无理由退货、有质量问题时限、有政策版本）
     */
    public record Facts(
            OfferStatus status,
            ProductStatus productStatus,
            ContentReviewStatus contentReviewStatus,
            boolean hasEffectivePrice,
            Boolean inStock,
            FulfillmentType fulfillmentType,
            SaleMode saleMode,
            ItemCondition condition,
            ReturnPolicy returnPolicy,
            List<DeliveryBy> deliveryModes,
            Map<String, Object> fulfillmentConfig,
            Integer handlingDays,
            BigDecimal productWeightLb,
            long capFlags,
            Boolean freightTemplateAvailable,
            Boolean taxRateConfigured,
            boolean perishable) {

        /** 不含生鲜事实的旧构造器（按不是生鲜判定）。 */
        public Facts(
                OfferStatus status,
                ProductStatus productStatus,
                ContentReviewStatus contentReviewStatus,
                boolean hasEffectivePrice,
                Boolean inStock,
                FulfillmentType fulfillmentType,
                SaleMode saleMode,
                ItemCondition condition,
                ReturnPolicy returnPolicy,
                List<DeliveryBy> deliveryModes,
                Map<String, Object> fulfillmentConfig,
                Integer handlingDays,
                BigDecimal productWeightLb,
                long capFlags,
                Boolean freightTemplateAvailable,
                Boolean taxRateConfigured) {
            this(
                    status,
                    productStatus,
                    contentReviewStatus,
                    hasEffectivePrice,
                    inStock,
                    fulfillmentType,
                    saleMode,
                    condition,
                    returnPolicy,
                    deliveryModes,
                    fulfillmentConfig,
                    handlingDays,
                    productWeightLb,
                    capFlags,
                    freightTemplateAvailable,
                    taxRateConfigured,
                    false);
        }

        /** 不含税率事实的旧构造器（税率不参与判定）。 */
        public Facts(
                OfferStatus status,
                ProductStatus productStatus,
                ContentReviewStatus contentReviewStatus,
                boolean hasEffectivePrice,
                Boolean inStock,
                FulfillmentType fulfillmentType,
                SaleMode saleMode,
                ItemCondition condition,
                ReturnPolicy returnPolicy,
                List<DeliveryBy> deliveryModes,
                Map<String, Object> fulfillmentConfig,
                Integer handlingDays,
                BigDecimal productWeightLb,
                long capFlags,
                Boolean freightTemplateAvailable) {
            this(
                    status,
                    productStatus,
                    contentReviewStatus,
                    hasEffectivePrice,
                    inStock,
                    fulfillmentType,
                    saleMode,
                    condition,
                    returnPolicy,
                    deliveryModes,
                    fulfillmentConfig,
                    handlingDays,
                    productWeightLb,
                    capFlags,
                    freightTemplateAvailable,
                    null);
        }

        /** 不含运费模板事实的旧构造器（运费模板不参与判定）。 */
        public Facts(
                OfferStatus status,
                ProductStatus productStatus,
                ContentReviewStatus contentReviewStatus,
                boolean hasEffectivePrice,
                Boolean inStock,
                FulfillmentType fulfillmentType,
                SaleMode saleMode,
                ItemCondition condition,
                ReturnPolicy returnPolicy,
                List<DeliveryBy> deliveryModes,
                Map<String, Object> fulfillmentConfig,
                Integer handlingDays,
                BigDecimal productWeightLb,
                long capFlags) {
            this(
                    status,
                    productStatus,
                    contentReviewStatus,
                    hasEffectivePrice,
                    inStock,
                    fulfillmentType,
                    saleMode,
                    condition,
                    returnPolicy,
                    deliveryModes,
                    fulfillmentConfig,
                    handlingDays,
                    productWeightLb,
                    capFlags,
                    null,
                    null);
        }
    }

    /** 标准实现集（纯函数入口，单测用）。 */
    public static List<ShelfBlocker> evaluate(Facts f) {
        return evaluate(STANDARD_EXTENSIONS, BizIdentityApi.forExtensions(null, 0L, null), f);
    }

    /** 上架原因的文案 key 前缀（英文同 message，中文给管理后台，变更 iteration-5 #779）。 */
    public static final String K = ShelfBlocker.KEY_PREFIX;

    /** @param identity offer 的业务身份（按商家与履约形态推算，平台 SPI 计划 R3） */
    public static List<ShelfBlocker> evaluate(ExtensionExecutor extensions, BizIdentity identity, Facts f) {
        List<ShelfBlocker> out = new ArrayList<>();
        if (f.status() == OfferStatus.BANNED) {
            out.add(new ShelfBlocker("BANNED", null, "The offer is suspended by the platform.", K + "BANNED"));
            return out;
        }
        if (f.status() == OfferStatus.ON_SHELF) {
            return out;
        }
        if (f.productStatus() == null) {
            out.add(new ShelfBlocker(
                    "PRODUCT_PENDING_REVIEW",
                    "productId",
                    "The new product is still under review.",
                    K + "PRODUCT_PENDING_REVIEW"));
        } else if (f.productStatus() != ProductStatus.ACTIVE) {
            out.add(new ShelfBlocker(
                    "PRODUCT_NOT_ACTIVE",
                    "productId",
                    "The product is " + f.productStatus().name().toLowerCase() + ".",
                    K + "PRODUCT_NOT_ACTIVE." + f.productStatus().name()));
        }
        if (f.contentReviewStatus() != ContentReviewStatus.APPROVED) {
            out.add(new ShelfBlocker(
                    "CONTENT_NOT_APPROVED",
                    "contentReviewStatus",
                    f.contentReviewStatus() == ContentReviewStatus.REJECTED
                            ? "The content review was rejected."
                            : "The content is waiting for review.",
                    K + "CONTENT_NOT_APPROVED."
                            + (f.contentReviewStatus() == ContentReviewStatus.REJECTED ? "rejected" : "pending")));
        }
        if (!f.hasEffectivePrice()) {
            out.add(new ShelfBlocker("NO_EFFECTIVE_PRICE", "price", "Set a price first.", K + "NO_EFFECTIVE_PRICE"));
        }
        if (Boolean.FALSE.equals(f.taxRateConfigured())) {
            // 价内含税站点：税码没配税率不能结算，也就不能上架（cn-#37，税率表 tax.cn-inclusive.rates）
            out.add(new ShelfBlocker(
                    "TAX_RATE_MISSING", "taxCode", "The tax code has no tax rate configured.", K + "TAX_RATE_MISSING"));
        }
        boolean physical = f.fulfillmentType() == FulfillmentType.PHYSICAL;
        if (physical && !Boolean.TRUE.equals(f.inStock())) {
            out.add(new ShelfBlocker("OUT_OF_STOCK", "stock", "No sellable stock.", K + "OUT_OF_STOCK"));
        }
        incompleteConfig(f, physical, out);
        out.addAll(extensions.all(
                OfferPublishCheckExt.class,
                ExtFacts.forLine(
                        identity,
                        Map.of(),
                        Map.of(),
                        f.capFlags(),
                        0L,
                        f.fulfillmentType() == null ? null : f.fulfillmentType().name()),
                OfferPublishCheckExt::check));
        return out;
    }

    /**
     * 上架前的配置完整性检查，阻断原因追加到 out：只支持现货、全新、一期开放的履约类型；退货政策必填（可退时天数为正）。实物还要求配送方式完整、
     * 商家配送填备货天数、商品重量为正、有可用运费模板；服务预约不检查履约配置；服务券与数字凭证要求履约配置存在且按履约同一套规则校验通过。
     */
    private static void incompleteConfig(Facts f, boolean physical, List<ShelfBlocker> out) {
        if (f.saleMode() != SaleMode.IN_STOCK) {
            out.add(new ShelfBlocker(
                    "NOT_SUPPORTED_YET",
                    "saleMode",
                    "Only in-stock selling is available.",
                    K + "NOT_SUPPORTED_YET.saleMode"));
        }
        if (f.condition() != ItemCondition.NEW) {
            out.add(new ShelfBlocker(
                    "NOT_SUPPORTED_YET",
                    "condition",
                    "Only new items are available.",
                    K + "NOT_SUPPORTED_YET.condition"));
        }
        if (!PHASE1_FULFILLMENT.contains(f.fulfillmentType())) {
            out.add(new ShelfBlocker(
                    "NOT_SUPPORTED_YET",
                    "fulfillmentType",
                    "This fulfillment type isn't available yet.",
                    K + "NOT_SUPPORTED_YET.fulfillmentType"));
        }
        ReturnPolicy rp = f.returnPolicy();
        if (rp == null) {
            out.add(missing("returnPolicy"));
        } else if (rp.returnable() && rp.returnDays() <= 0) {
            out.add(missing("returnPolicy.returnDays"));
        } else if (f.perishable() && !rp.usableForPerishable()) {
            // 没有时限会落回普通商品的退货规则，买家看到的承诺就错了
            out.add(missing("returnPolicy.qualityHours"));
        } else if (physical && SiteContext.chinaSite() && !rp.exemptionStated()) {
            // 存量商品没写法定理由的，补上才能上架（cn-#167）
            out.add(missing("returnPolicy.exemptReason"));
        }
        if (physical) {
            if (f.deliveryModes() != null && f.deliveryModes().stream().anyMatch(Objects::isNull)) {
                out.add(missing("deliveryModes"));
            }
            if (f.deliveryModes() != null
                    && f.deliveryModes().contains(DeliveryBy.SELLER)
                    && f.handlingDays() == null) {
                // 商家配送须填备货天数（管理后台“商品编辑”）
                out.add(missing("handlingDays"));
            }
            if (f.productWeightLb() == null || f.productWeightLb().signum() <= 0) {
                out.add(missing("product.weightLb"));
            }
            if (Boolean.FALSE.equals(f.freightTemplateAvailable())) {
                // 实物须有可用运费模板：指定模板启用，或卖家该配送方有默认模板兜底（iteration-4 #337）
                out.add(new ShelfBlocker(
                        "CONFIG_INCOMPLETE",
                        "freightTemplateId",
                        "Set up a shipping template first.",
                        K + "CONFIG_INCOMPLETE.freightTemplateId"));
            }
        } else if (f.fulfillmentType() == FulfillmentType.SERVICE_APPOINTMENT) {
            // 服务 offer 没有履约配置：服务类型与所需资质在服务产品的 service_spec（迭代 6 切片 6A）
            return;
        } else if (PHASE1_FULFILLMENT.contains(f.fulfillmentType())
                && (f.fulfillmentConfig() == null || f.fulfillmentConfig().isEmpty())) {
            out.add(missing("fulfillmentConfig"));
        } else if (PHASE1_FULFILLMENT.contains(f.fulfillmentType())) {
            // 服务券 / 凭证的履约配置按履约同一套校验（总次数、有效期、门店、退款策略；凭证来源与发放方式；迭代 5 切片 5A）
            for (VirtualConfig.Issue i : VirtualConfig.validate(f.fulfillmentType(), f.fulfillmentConfig())) {
                out.add(new ShelfBlocker(
                        "CONFIG_INCOMPLETE",
                        i.field(),
                        com.yuanyuan.common.i18n.DefaultMessages.find(i.text()).orElse("Invalid " + i.field() + "."),
                        i.text().key(),
                        i.text().args()));
            }
        }
    }

    private static ShelfBlocker missing(String field) {
        return new ShelfBlocker("CONFIG_INCOMPLETE", field, "Missing " + field + ".", K + "CONFIG_INCOMPLETE." + field);
    }
}
