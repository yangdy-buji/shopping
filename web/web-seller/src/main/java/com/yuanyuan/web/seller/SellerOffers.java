package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import com.yuanyuan.product.api.CatalogAdminApi.OfferQuery;
import com.yuanyuan.product.api.CreatedVia;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferSellerApi.SaveOfferCommand;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import java.util.List;
import org.springframework.stereotype.Component;

/** 商家报价的固定口径：只卖实物现货，由商家自己发货，用商家自己的默认运费。 */
@Component
class SellerOffers {

    private static final String POLICY_VERSION = "seller-form";

    private final OfferSellerApi offers;

    SellerOffers(OfferSellerApi offers) {
        this.offers = offers;
    }

    /** @param handlingDays 为空时用发货仓的备货天数 */
    record SellerOfferTermsJson(
            Integer handlingDays, Boolean returnable, Integer returnDays, Boolean buyerPaysReturnShipping) {}

    /**
     * @param warehouse 商家的发货仓：没填备货天数时用它的
     * @param fallback 没填退货政策时用类目默认
     */
    SaveOfferCommand command(
            String requestId,
            Long offerId,
            Integer version,
            Long productId,
            Long submissionId,
            String sellerSku,
            SellerOfferTermsJson terms,
            WarehouseView warehouse,
            ReturnPolicy fallback) {
        SellerOfferTermsJson t = terms == null ? new SellerOfferTermsJson(null, null, null, null) : terms;
        return new SaveOfferCommand(
                requestId,
                offerId,
                version,
                productId,
                submissionId,
                sellerSku,
                ItemCondition.NEW,
                SaleMode.IN_STOCK,
                FulfillmentType.PHYSICAL,
                null,
                List.of(DeliveryBy.SELLER),
                null,
                t.handlingDays() == null ? warehouse.handlingDays() : t.handlingDays(),
                null,
                policy(t, fallback),
                false,
                null,
                CreatedVia.FORM,
                false,
                false);
    }

    private static ReturnPolicy policy(SellerOfferTermsJson t, ReturnPolicy fallback) {
        if (t.returnable() == null) {
            return fallback;
        }
        if (!t.returnable()) {
            return new ReturnPolicy(false, 0, false, POLICY_VERSION);
        }
        int days = t.returnDays() == null ? 0 : t.returnDays();
        // 中国站网购七天无理由退货是法定下限
        if (days < (SiteContext.chinaSite() ? 7 : 1) || days > 365) {
            throw SellerArguments.invalid();
        }
        return new ReturnPolicy(true, days, Boolean.TRUE.equals(t.buyerPaysReturnShipping()), POLICY_VERSION);
    }

    /** 只能对自己在卖的产品提修改建议。 */
    void requireListed(long sellerId, long productId) {
        if (offers.listOffers(
                                sellerId,
                                new OfferQuery(null, null, productId, null, null, sellerId),
                                new PageQuery(1, 1))
                        .total()
                == 0) {
            throw new BizException(ProductError.PRODUCT_NOT_FOUND);
        }
    }
}
