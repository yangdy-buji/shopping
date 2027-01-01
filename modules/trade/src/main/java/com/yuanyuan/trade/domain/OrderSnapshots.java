package com.yuanyuan.trade.domain;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.trade.api.SaleAttr;
import java.util.List;

/** 订单行快照（交易“领域模型”ProductSnapshot / OfferSnapshot / AfterSalePolicy）：产品层与商家层分开保存，落库为 JSON。 */
public final class OrderSnapshots {

    private OrderSnapshots() {}

    /**
     * 型号快照上没有（OfferSnapshotView 不带型号，变更 #17），一期为空；品牌取商品卡片。
     *
     * @param categoryId 下单时的后台类目（结算按类目取扣点，变更 iteration-5 #1063）；更早的订单为空
     */
    public record ProductSnapshot(
            long productId,
            long familyId,
            String gtin,
            String brand,
            String model,
            String productType,
            List<SaleAttr> specs,
            long productVersion,
            Long categoryId) {}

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
            java.util.Map<String, Object> fulfillmentConfig,
            String serviceType,
            java.util.Set<String> requiredLicenses) {

        /** 迭代 6 之前的形态（只有服务行有服务类型与所需资质）。 */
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
                String hazmatClass,
                java.util.Map<String, Object> fulfillmentConfig) {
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
                    fulfillmentConfig,
                    null,
                    null);
        }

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

    public record AfterSalePolicy(
            int returnDays,
            boolean refundOnly,
            boolean freeReturn,
            String policyVersion,
            String completedServiceRefund,
            Integer qualityHours) {

        /** 不含生鲜质量问题时限的旧构造器（cn-#145）。 */
        public AfterSalePolicy(
                int returnDays,
                boolean refundOnly,
                boolean freeReturn,
                String policyVersion,
                String completedServiceRefund) {
            this(returnDays, refundOnly, freeReturn, policyVersion, completedServiceRefund, null);
        }

        public AfterSalePolicy(int returnDays, boolean refundOnly, boolean freeReturn, String policyVersion) {
            this(returnDays, refundOnly, freeReturn, policyVersion, null);
        }
    }

    /** 送装一体在下单时占用的上门时段（order_item.service_appointment）。 */
    public record ServiceAppointment(
            String holdNo,
            long slotId,
            long providerId,
            java.time.LocalDate date,
            String windowCode,
            java.time.LocalTime windowStart,
            java.time.LocalTime windowEnd,
            String timeZone) {}

    /**
     * 同城即时配送的下单快照（cn-#170）：从哪家门店送、算配送费用的直线距离、答应买家的送出时间。收货位置在收货地址快照里。
     *
     * @param readyAt 下单时预计备好、可以叫骑手的时间
     */
    public record InstantDelivery(long storeId, String storeName, Integer distanceMeters, java.time.Instant readyAt) {}
}
