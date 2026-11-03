package com.yuanyuan.merchant.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.SellerRow;
import com.yuanyuan.merchant.infrastructure.ShopMapper;
import com.yuanyuan.merchant.infrastructure.ShopRow;
import org.springframework.stereotype.Service;

@Service
class MerchantService implements MerchantApi {

    private final SellerMapper sellers;
    private final ShopMapper shops;

    MerchantService(SellerMapper sellers, ShopMapper shops) {
        this.sellers = sellers;
        this.shops = shops;
    }

    @Override
    public SellerView getSeller(long sellerId) {
        SellerRow r = sellers.selectById(sellerId);
        if (r == null) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.seller"));
        }
        return new SellerView(r.id, r.name, r.type, r.status);
    }

    @Override
    public ShopView getShop(long shopId) {
        ShopRow r = shops.selectById(shopId);
        if (r == null) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.shop"));
        }
        return new ShopView(r.id, r.sellerId, r.name, r.logoUrl, r.status);
    }
}
