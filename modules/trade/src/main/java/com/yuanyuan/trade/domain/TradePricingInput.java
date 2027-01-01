package com.yuanyuan.trade.domain;

import com.yuanyuan.pricing.core.TaxResult;
import com.yuanyuan.trade.api.CouponMode;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 交易计价输入（计价上下文之外、交易步骤需要的买家选择）。
 *
 * @param receiver 收货地址快照（CART / DISPLAY 为空）
 * @param shippingByGroup 分组键 → STANDARD / EXPEDITED，未指定用 STANDARD
 * @param promoCode 结算页输入的优惠码（迭代 2 营销为 SPI 桩）
 * @param reusableTax 同一会话上次的税务结果与输入摘要（摘要一致时复用，不再调用税务引擎）
 * @param couponMode 选券模式（AUTO 自动选优 / MANUAL 用两个槽位 / NONE 不用券），空按 AUTO
 * @param itemCouponId 商品券槽位（MANUAL）
 * @param shippingCouponId 运费券槽位（MANUAL）
 * @param servicesByLine 主行键 → 已勾选的可选服务 offer（迭代 6 切片 6A）；为空没有可选服务，INCLUDED 服务照常展开
 * @param slotLineKeys 已选时段的服务行键（送装一体校验 SLOT_REQUIRED）
 * @param pickup 买家选了到店自提时的选择（cn-#144），快递为空
 */
public record TradePricingInput(
        ReceiverSnapshot receiver,
        Map<String, String> shippingByGroup,
        String promoCode,
        String deviceId,
        String clientIp,
        TaxReuse reusableTax,
        CouponMode couponMode,
        Long itemCouponId,
        Long shippingCouponId,
        Map<String, List<Long>> servicesByLine,
        Set<String> slotLineKeys,
        CheckoutSession.PickupChoice pickup,
        InstantTarget instant) {

    /** 即时配送之前的构造。 */
    public TradePricingInput(
            ReceiverSnapshot receiver,
            Map<String, String> shippingByGroup,
            String promoCode,
            String deviceId,
            String clientIp,
            TaxReuse reusableTax,
            CouponMode couponMode,
            Long itemCouponId,
            Long shippingCouponId,
            Map<String, List<Long>> servicesByLine,
            Set<String> slotLineKeys,
            CheckoutSession.PickupChoice pickup) {
        this(
                receiver,
                shippingByGroup,
                promoCode,
                deviceId,
                clientIp,
                reusableTax,
                couponMode,
                itemCouponId,
                shippingCouponId,
                servicesByLine,
                slotLineKeys,
                pickup,
                null);
    }

    /** 门店自提之前的构造。 */
    public TradePricingInput(
            ReceiverSnapshot receiver,
            Map<String, String> shippingByGroup,
            String promoCode,
            String deviceId,
            String clientIp,
            TaxReuse reusableTax,
            CouponMode couponMode,
            Long itemCouponId,
            Long shippingCouponId,
            Map<String, List<Long>> servicesByLine,
            Set<String> slotLineKeys) {
        this(
                receiver,
                shippingByGroup,
                promoCode,
                deviceId,
                clientIp,
                reusableTax,
                couponMode,
                itemCouponId,
                shippingCouponId,
                servicesByLine,
                slotLineKeys,
                null);
    }

    /** 迭代 6 之前的构造。 */
    public TradePricingInput(
            ReceiverSnapshot receiver,
            Map<String, String> shippingByGroup,
            String promoCode,
            String deviceId,
            String clientIp,
            TaxReuse reusableTax,
            CouponMode couponMode,
            Long itemCouponId,
            Long shippingCouponId) {
        this(
                receiver,
                shippingByGroup,
                promoCode,
                deviceId,
                clientIp,
                reusableTax,
                couponMode,
                itemCouponId,
                shippingCouponId,
                Map.of(),
                Set.of());
    }

    /** 购物车合计：只带可选服务（不校验时段）。 */
    public static TradePricingInput cart(Map<String, List<Long>> servicesByLine) {
        return new TradePricingInput(
                null, Map.of(), null, null, null, null, CouponMode.AUTO, null, null, servicesByLine, Set.of());
    }

    public TradePricingInput(
            ReceiverSnapshot receiver,
            Map<String, String> shippingByGroup,
            String promoCode,
            String deviceId,
            String clientIp,
            TaxReuse reusableTax) {
        this(receiver, shippingByGroup, promoCode, deviceId, clientIp, reusableTax, CouponMode.AUTO, null, null);
    }

    public static TradePricingInput empty() {
        return new TradePricingInput(null, Map.of(), null, null, null, null);
    }

    /**
     * 即时配送要送到哪（cn-#170）。单独带而不取 receiver：选了自提时 receiver 是门店，仍要告诉买家改成即时配送行不行。
     *
     * @param selected 买家选了即时配送
     * @param address 有收货地址
     * @param longitude 地址的地图位置（gcj02），没标为空
     */
    public record InstantTarget(
            boolean selected, boolean address, java.math.BigDecimal longitude, java.math.BigDecimal latitude) {}

    /** @param inputDigest 收货地址 + 应税行金额 + 分组发货地的摘要 */
    public record TaxReuse(String inputDigest, TaxResult result) {}
}
