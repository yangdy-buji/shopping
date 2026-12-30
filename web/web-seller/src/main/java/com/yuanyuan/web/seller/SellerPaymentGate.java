package com.yuanyuan.web.seller;

import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.payment.api.SellerPayoutApi;
import org.springframework.stereotype.Component;

/**
 * 中国站入驻商家没开通微信支付收款时，买家下了单也付不了款，所以先不让上架（iteration-5 #1074）。联营商家和美国站由平台收款，不受影响。
 */
@Component
class SellerPaymentGate {

    /** 文案 key 为 SHELF_BLOCKER.PAYMENT_NOT_READY。 */
    static final String CODE = "PAYMENT_NOT_READY";

    private final MerchantApi merchants;
    private final SellerPayoutApi payouts;

    SellerPaymentGate(MerchantApi merchants, SellerPayoutApi payouts) {
        this.merchants = merchants;
        this.payouts = payouts;
    }

    boolean ready(long sellerId) {
        return !SiteContext.chinaSite()
                || merchants.getSeller(sellerId).cooperationMode() != CooperationMode.MARKETPLACE
                || payouts.account(sellerId)
                        .filter(SellerPayoutApi.SellerPayoutAccount::active)
                        .isPresent();
    }
}
