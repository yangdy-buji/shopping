package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.util.List;

/**
 * 计价子域对外接口（专题“价格与金额一致性”§6.2；设计子包 trade.api.pricing 并入 api）。CONFIRM / SUBMIT 经 {@link CheckoutApi}；
 * DISPLAY 给详情页算“预估到手价”（匿名结果按 offerId + 价格版本 + 营销 promotionVersionDigest 缓存 60 秒，收到 PriceChanged、PromotionChanged 失效），
 * CART 给购物车与加购浮层算小计与优惠预估。调用方 web-buyer。迭代 2 营销为空实现，estimatedFinalPrice = effectivePrice。
 */
public interface PriceCalcApi {

    /** 详情页预估到手价；userId、zip 可空。 */
    List<DisplayPriceView> display(DisplayPriceQuery query);

    /** 购物车小计与优惠预估（游客 userId 为空）。 */
    CartPriceView cart(Long userId, List<CartLineInput> lines);

    /**
     * 详情页按邮编预计送达（phase1-closeout A10，iteration-4 #334）：选仓预演（不锁库存）+ 履约时效，与结算页同一口径
     * （SplitStep 的预演与 estimateDelivery，配送方式 STANDARD）；配送限制、无仓可发、无运费模板或地区不可配送时 deliverable = false 并给原因。
     * 只读、无副作用。邮编只用于计算，不落日志。
     */
    DeliveryPreviewView deliveryPreview(long offerId, String zip, Quantity quantity);

    /**
     * 中国站详情页与购物车的运费与预计送达试算（cn-#99）：按收货省份选仓预演（不锁库存）、按运费模板算标准配送的基础运费、估算送达日期，
     * 与结算页同一口径（同一卖家的多件商品合并计一次运费）。运费未扣包邮活动。只读、无副作用。
     *
     * @param regionCode 收货地 6 位行政区划代码，省级即可；到市级时平台自营仓发货的商品可以用承运商给的预计送达（cn-#126）
     */
    ShippingPreviewView shippingPreview(List<ShippingPreviewLine> lines, String regionCode);

    record ShippingPreviewLine(long offerId, Quantity quantity) {}

    /**
     * @param shippable false 表示没有实物商品，无需配送，其余字段为空
     * @param freight 标准配送的基础运费；不可配送时为空
     * @param reasonCode 不可配送原因码（同 {@link DeliveryPreviewView}）
     * @param carrierCode 送达日期来自承运商时为它的标准码（SF，cn-#126）；按平台时效表估算时为空
     */
    record ShippingPreviewView(
            boolean shippable,
            boolean deliverable,
            Money freight,
            java.time.LocalDate earliest,
            java.time.LocalDate latest,
            boolean beforeCutoff,
            String reasonCode,
            String reasonKey,
            List<String> reasonArgs,
            String reason,
            String carrierCode) {
        public ShippingPreviewView {
            reasonArgs = reasonArgs == null ? List.of() : List.copyOf(reasonArgs);
        }

        public ShippingPreviewView(
                boolean shippable,
                boolean deliverable,
                Money freight,
                java.time.LocalDate earliest,
                java.time.LocalDate latest,
                boolean beforeCutoff,
                String reasonCode,
                String reasonKey,
                List<String> reasonArgs,
                String reason) {
            this(
                    shippable,
                    deliverable,
                    freight,
                    earliest,
                    latest,
                    beforeCutoff,
                    reasonCode,
                    reasonKey,
                    reasonArgs,
                    reason,
                    null);
        }
    }

    /**
     * @param shippable false 表示非实物（券、凭证、服务），无需配送，其余字段为空
     * @param earliest 预计最早送达（收货地业务日），不可配送或无法估算时为空
     * @param reasonCode 不可配送原因码（price.warning 的码：UNDELIVERABLE / SHIP_RESTRICTED / OUT_OF_STOCK）
     * @param reasonKey 原因文案 key（调用方按 Locale 解析），reason 为英文兜底
     */
    record DeliveryPreviewView(
            long offerId,
            boolean shippable,
            boolean deliverable,
            java.time.LocalDate earliest,
            java.time.LocalDate latest,
            boolean beforeCutoff,
            String reasonCode,
            String reasonKey,
            List<String> reasonArgs,
            String reason) {
        public DeliveryPreviewView {
            reasonArgs = reasonArgs == null ? List.of() : List.copyOf(reasonArgs);
        }
    }

    /**
     * @param lineKey 游客购物车由前端传入
     * @param quantity 设计为 int；数量统一用 Quantity（总纲 §11，变更 #26）
     */
    record CartLineInput(
            String lineKey,
            long offerId,
            Long planId,
            List<Long> serviceOfferIds,
            Quantity quantity,
            boolean selected) {}

    record DisplayPriceQuery(List<Long> offerIds, Long userId, String zip) {}

    /** @param estimated true 表示结果含“领券后约”的预估 */
    record DisplayPriceView(
            long offerId,
            Money regularPrice,
            Money effectivePrice,
            Money estimatedFinalPrice,
            List<String> promotionTags,
            CouponHint bestCoupon,
            long priceVersion,
            boolean estimated) {}

    /** 预估到手价用到的券；claimed = true → “到手价 $X”，false → “领券后约 $X”并展示领券入口。 */
    record CouponHint(Long couponId, Long templateId, boolean claimed, Money discount) {}

    record CartPriceView(
            Money itemAmount,
            Money orderPromo,
            Money estimatedCoupon,
            Money estimatedSubtotal,
            List<SellerPromoHint> hints) {}

    /**
     * 按卖家的凑单提示（iteration-4 #331）：text 为英文兜底，messageKey + args 供调用方按 Locale 解析。
     *
     * @param gapToNextTier 还差多少达到下一档
     */
    record SellerPromoHint(long sellerId, String text, Money gapToNextTier, String messageKey, List<String> args) {
        public SellerPromoHint {
            args = args == null ? List.of() : List.copyOf(args);
        }

        /** 旧签名：无文案 key。 */
        public SellerPromoHint(long sellerId, String text, Money gapToNextTier) {
            this(sellerId, text, gapToNextTier, null, List.of());
        }
    }
}
