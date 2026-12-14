package com.yuanyuan.payment.api;

/**
 * 支付方式（设计在 payment.spi；放在本模块 api 供交易、web-buyer 使用——它们不能依赖渠道模块，channel-payment.api 有同名枚举，由本模块映射，变更 #18）。
 * US_BANK_ACCOUNT 仅用于二期商家保证金充值。
 *
 * <p>NONE：内部方式，没有渠道（零元单“无需支付”，provider = internal，变更 iteration-5 #781）；只由 {@link PaymentApi#settleWithoutCharge}
 * 写入，不映射到渠道枚举、不参与路由、不能发起渠道支付或退款。
 */
public enum PaymentMethodType {
    CARD,
    APPLE_PAY,
    GOOGLE_PAY,
    PAYPAL,
    US_BANK_ACCOUNT,
    /** 微信支付（支付契约 1.1，中国站 cn-#7）。 */
    WECHAT_PAY,
    /** 支付宝（支付契约 1.1，中国站 cn-#7）。 */
    ALIPAY,
    NONE;

    /**
     * 这种支付方式能否在该发起端（请求头 {@code X-Client-Type}）使用：收银台列表与发起付款共用这一处判定，列出来的就付得了。
     *
     * <ul>
     *   <li>微信小程序：只有微信支付（JSAPI，{@code wx.requestPayment}）；
     *   <li>App：除支付宝外都可用（支付宝 App 支付没做，cn-#32）；
     *   <li>网页（web / h5 / 缺省）：都可用，站点实际给哪些由支付路由决定。
     * </ul>
     *
     * <p>以后加支付宝小程序时，在 {@code ClientHeaders} 加发起端并在这里只放行支付宝；须先让支付宝接入包支持小程序收银台
     * （{@code my.tradePay}），否则会列出付不了的选项。
     *
     * @param clientType web / h5 / miniprogram / app，为空按网页
     */
    public boolean availableOn(String clientType) {
        return switch (clientType == null ? CLIENT_WEB : clientType) {
            case CLIENT_MINIPROGRAM -> this == WECHAT_PAY;
            case CLIENT_APP -> this != ALIPAY;
            default -> true;
        };
    }

    /** 发起端取值与 common 的 {@code ClientHeaders.WEB} / {@code MINIPROGRAM} / {@code APP} 一致（本模块不依赖 Servlet 层）。 */
    private static final String CLIENT_WEB = "web";

    private static final String CLIENT_MINIPROGRAM = "miniprogram";

    private static final String CLIENT_APP = "app";
}
