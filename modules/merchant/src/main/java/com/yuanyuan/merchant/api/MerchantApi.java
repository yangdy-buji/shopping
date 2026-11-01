package com.yuanyuan.merchant.api;

/** 商家与店铺查询（用户、商家与权限）。一期只有自营一条数据。 */
public interface MerchantApi {

    /** 自营卖家与店铺（一期唯一）。 */
    long SELF_SELLER_ID = 1L;

    long SELF_SHOP_ID = 1L;

    SellerView getSeller(long sellerId);

    ShopView getShop(long shopId);

    record SellerView(long sellerId, String name, String type, String status) {}

    record ShopView(long shopId, long sellerId, String name, String logoUrl, String status) {}
}
