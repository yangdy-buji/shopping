package com.yuanyuan.merchant.api;

import java.util.List;

/** 商家与店铺查询（用户、商家与权限）。一期只有自营一条数据。 */
public interface MerchantApi {

    /** 自营卖家与店铺（一期唯一）。 */
    long SELF_SELLER_ID = 1L;

    long SELF_SHOP_ID = 1L;

    SellerView getSeller(long sellerId);

    ShopView getShop(long shopId);

    record SellerView(long sellerId, String name, String type, String status) {}

    record ShopView(long shopId, long sellerId, String name, String logoUrl, String status) {}

    // ---------------- 迭代 5 切片 5A：门店（服务券核销地点，变更 iteration-5 #9） ----------------

    /** 卖家的门店（按 id）；activeOnly = true 只返回 ACTIVE。 */
    List<StoreView> listStores(long sellerId, boolean activeOnly);

    /** 按 id 批量取门店（含停用；不存在的不返回）。 */
    List<StoreView> getStores(List<Long> storeIds);

    /** 门店是否可核销：属于该卖家且 ACTIVE（设计 canRedeemAt；一期核销员不绑定门店，按权限）。 */
    boolean canRedeemAt(long sellerId, long storeId);

    /** 新建（id 为空）或按 expectedVersion 修改门店；返回保存后的门店。 */
    StoreView saveStore(SaveStoreCommand cmd);

    /** @param status ACTIVE / DISABLED */
    record StoreView(
            long id,
            long sellerId,
            String name,
            String address,
            String city,
            String state,
            String zip,
            String timezone,
            String status,
            int version) {

        /** 一行展示地址。 */
        public String displayAddress() {
            return address + ", " + city + ", " + state + " " + zip;
        }
    }

    record SaveStoreCommand(
            Long id,
            long sellerId,
            String name,
            String address,
            String city,
            String state,
            String zip,
            String timezone,
            String status,
            Integer expectedVersion) {}
}
