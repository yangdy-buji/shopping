package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.domain.OfferDisplay;
import com.yuanyuan.trade.domain.OrderSnapshots;
import com.yuanyuan.trade.infrastructure.TradeJson;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/**
 * 下单快照（订单行 product_snapshot / offer_snapshot / after_sale_policy 与承诺发货时间；从 {@link OrderPlacementService} 拆出的纯函数）。
 * 快照在下单时冻结：售后（退货天数、免费退货）、履约（重量、危险品等级）与 FTC 迟发判定都以它为准，不再回读商品当前值。
 */
final class OrderSnapshotFactory {

    /** 业务日时区（总纲 §11：业务日按站点业务日时区）。 */
    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private OrderSnapshotFactory() {}

    /** 产品快照；offer 快照缺失（商品已不可读）时只保留产品 id。 */
    static String productSnapshot(OfferSnapshotView os, PriceLine pl, Map<Long, String> brands) {
        return TradeJson.write(
                os == null
                        ? new OrderSnapshots.ProductSnapshot(
                                pl.productId(), 0, null, null, null, null, List.of(), 0, null)
                        : new OrderSnapshots.ProductSnapshot(
                                os.productId(),
                                os.familyId(),
                                os.gtin(),
                                brands.get(os.productId()),
                                null,
                                os.productType() == null
                                        ? null
                                        : os.productType().name(),
                                OfferDisplay.saleAttrs(os),
                                os.productVersion(),
                                os.categoryId()));
    }

    /** offer 快照（迭代 3 起含重量与危险品等级，建履约单时据此估算包裹与过滤承运服务）。 */
    static String offerSnapshot(OfferSnapshotView os, PriceLine pl) {
        return TradeJson.write(
                os == null
                        ? new OrderSnapshots.OfferSnapshot(
                                pl.offerId(),
                                null,
                                null,
                                null,
                                pl.fulfillmentType(),
                                null,
                                null,
                                null,
                                false,
                                0,
                                null,
                                null)
                        : new OrderSnapshots.OfferSnapshot(
                                os.offerId(),
                                os.sellerSku(),
                                os.condition() == null ? null : os.condition().name(),
                                os.saleMode() == null ? null : os.saleMode().name(),
                                os.fulfillmentType(),
                                os.handlingDays(),
                                os.warranty() == null ? null : os.warranty().name(),
                                os.returnPolicy() == null
                                        ? null
                                        : os.returnPolicy().policyVersion(),
                                os.giftOnly(),
                                os.offerVersion(),
                                os.weightLb(),
                                hazmatClass(os),
                                os.fulfillmentType() == FulfillmentType.PHYSICAL ? null : os.fulfillmentConfig(),
                                os.serviceSpec() == null || os.serviceSpec().kind() == null
                                        ? null
                                        : os.serviceSpec().kind().name(),
                                os.serviceSpec() == null
                                        ? null
                                        : os.serviceSpec().requiredLicenses()));
    }

    /** 售后政策快照：退货天数与是否免费退货（买家承担退货运费 = 否）取下单时的退货政策版本。 */
    static String afterSalePolicy(OfferSnapshotView os) {
        // 服务行：主商品退货时已完工服务费的规则（下单前已公示，默认 SELLER_FAULT，售后按快照执行）
        if (os != null && os.serviceSpec() != null) {
            String rule = os.serviceSpec().completedServiceRefund();
            return TradeJson.write(
                    new OrderSnapshots.AfterSalePolicy(0, true, false, null, rule == null ? "SELLER_FAULT" : rule));
        }
        return TradeJson.write(
                os == null || os.returnPolicy() == null
                        ? new OrderSnapshots.AfterSalePolicy(0, false, false, null)
                        : new OrderSnapshots.AfterSalePolicy(
                                os.returnPolicy().returnDays(),
                                // 生鲜只能仅退款，时限随订单固定（cn-#145）
                                os.returnPolicy().qualityHours() != null,
                                !os.returnPolicy().buyerPaysReturnShipping(),
                                os.returnPolicy().policyVersion(),
                                null,
                                os.returnPolicy().qualityHours()));
    }

    /** 承诺发货日的业务日末（站点业务日时区当天 23:59:59.999，存 UTC）；FulfillCommand.promisedShipBy 与 FTC 迟发判定用。 */
    static LocalDateTime promisedShipBy(LocalDate shipBy) {
        return LocalDateTime.ofInstant(
                shipBy.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant().minusMillis(1), ZoneOffset.UTC);
    }

    /** 危险品等级：配送限制优先，其次合规信息（履约按它过滤承运服务）。 */
    static String hazmatClass(OfferSnapshotView os) {
        if (os.shipRestriction() != null && os.shipRestriction().hazmatClass() != null) {
            return os.shipRestriction().hazmatClass();
        }
        if (os.compliance() != null
                && os.compliance().hazmat() != null
                && os.compliance().hazmat().hazmat()) {
            return os.compliance().hazmat().hazmatClass();
        }
        return null;
    }
}
