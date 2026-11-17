package com.yuanyuan.spi.payment;

/**
 * 支付方式预览（不含完整卡号）。
 *
 * @param fingerprint 支付方式身份：卡与钱包为卡指纹，PayPal 为 {@code "paypal:" + payer id}
 */
public record MethodPreview(
        String channelPaymentMethodId,
        MethodType method,
        String fingerprint,
        String brand,
        String last4,
        Integer expMonth,
        Integer expYear,
        String country) {

    /** 只输出方式、品牌与尾号：指纹、有效期、国家都属于卡信息（TCK 校验）。 */
    @Override
    public String toString() {
        return "MethodPreview[method=" + method + ", brand=" + brand + ", last4=" + last4 + "]";
    }
}
