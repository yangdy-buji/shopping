package com.yuanyuan.trade.domain;

import com.yuanyuan.trade.api.SaleAttr;
import java.util.List;

/** 订单行快照（交易“领域模型”ProductSnapshot / OfferSnapshot / AfterSalePolicy）：产品层与商家层分开保存，落库为 JSON。 */
public final class OrderSnapshots {

    private OrderSnapshots() {}

    /** 型号快照上没有（OfferSnapshotView 不带型号，变更 #17），一期为空；品牌取商品卡片。 */
    public record ProductSnapshot(
            long productId,
            long familyId,
            String gtin,
            String brand,
            String model,
            String productType,
            List<SaleAttr> specs,
            long productVersion) {}

    public record OfferSnapshot(
            long offerId,
            String sellerSku,
            String condition,
            String saleMode,
            String fulfillmentType,
            Integer handlingDays,
            String warrantyTerms,
            String returnPolicyVersion,
            boolean giftOnly,
            long offerVersion) {}

    public record AfterSalePolicy(int returnDays, boolean refundOnly, boolean freeReturn, String policyVersion) {}
}
