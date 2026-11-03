package com.yuanyuan.trade.domain;

import com.yuanyuan.common.model.FulfillmentType;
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

    /**
     * @param weightLb / hazmatClass 迭代 3 追加（变更 iteration-3 #103）：建履约单时由交易带给履约（FulfillCommand，契约 #11）；更早的订单为空，履约进人工打单队列
     */
    public record OfferSnapshot(
            long offerId,
            String sellerSku,
            String condition,
            String saleMode,
            FulfillmentType fulfillmentType,
            Integer handlingDays,
            String warrantyTerms,
            String returnPolicyVersion,
            boolean giftOnly,
            long offerVersion,
            java.math.BigDecimal weightLb,
            String hazmatClass,
            java.util.Map<String, Object> fulfillmentConfig) {

        /** 迭代 5 之前的形态（实物没有履约配置；旧快照反序列化时 fulfillmentConfig 为空）。 */
        public OfferSnapshot(
                long offerId,
                String sellerSku,
                String condition,
                String saleMode,
                FulfillmentType fulfillmentType,
                Integer handlingDays,
                String warrantyTerms,
                String returnPolicyVersion,
                boolean giftOnly,
                long offerVersion,
                java.math.BigDecimal weightLb,
                String hazmatClass) {
            this(
                    offerId,
                    sellerSku,
                    condition,
                    saleMode,
                    fulfillmentType,
                    handlingDays,
                    warrantyTerms,
                    returnPolicyVersion,
                    giftOnly,
                    offerVersion,
                    weightLb,
                    hazmatClass,
                    null);
        }
    }

    public record AfterSalePolicy(int returnDays, boolean refundOnly, boolean freeReturn, String policyVersion) {}
}
