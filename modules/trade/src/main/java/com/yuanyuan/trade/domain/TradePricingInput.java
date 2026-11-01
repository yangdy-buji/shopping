package com.yuanyuan.trade.domain;

import com.yuanyuan.pricing.core.TaxResult;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import java.util.Map;

/**
 * 交易计价输入（计价上下文之外、交易步骤需要的买家选择）。
 *
 * @param receiver 收货地址快照（CART / DISPLAY 为空）
 * @param shippingByGroup 分组键 → STANDARD / EXPEDITED，未指定用 STANDARD
 * @param promoCode 结算页输入的优惠码（迭代 2 营销为 SPI 桩）
 * @param reusableTax 同一会话上次的税务结果与输入摘要（摘要一致时复用，不再调用税务引擎）
 */
public record TradePricingInput(
        ReceiverSnapshot receiver,
        Map<String, String> shippingByGroup,
        String promoCode,
        String deviceId,
        String clientIp,
        TaxReuse reusableTax) {

    public static TradePricingInput empty() {
        return new TradePricingInput(null, Map.of(), null, null, null, null);
    }

    /** @param inputDigest 收货地址 + 应税行金额 + 分组发货地的摘要 */
    public record TaxReuse(String inputDigest, TaxResult result) {}
}
