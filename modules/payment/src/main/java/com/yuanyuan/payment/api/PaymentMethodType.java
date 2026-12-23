package com.yuanyuan.payment.api;

import java.util.Map;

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
     * 这种支付方式能否在该发起端使用：收银台列表与发起付款共用这一处判定，列出来的就付得了。
     *
     * <ul>
     *   <li>{@code miniprogram} 微信小程序：只有微信支付（JSAPI，{@code wx.requestPayment}）；
     *   <li>{@code app}：没有支付宝、微信支付（App 支付都没做；微信扫码不支持长按与相册识别，扫不了自己的屏幕）；
     *   <li>{@code h5} 手机浏览器：扫码同上付不了，微信支付只能走 H5 支付（跳到微信付款），商户号开通并打开开关后才有，见
     *       {@link #availableOn(String, Map)}；只看发起端时按没有；
     *   <li>{@code wechat-h5} 手机上的微信内置浏览器：没有支付宝（微信不放行支付宝收银台）；微信支付走公众号 JSAPI
     *       （{@code WeixinJSBridge}，cn-#68），还没有公众号 openid 的买家先经微信静默授权取得（收银台选项给出授权地址）；
     *   <li>{@code wechat-web} 电脑版微信里的浏览器：没有支付宝，微信支付扫码用手机扫；
     *   <li>{@code web} 电脑浏览器或缺省：都可用。
     * </ul>
     * 站点实际给哪些仍由支付路由决定。
     *
     * <p>以后加支付宝小程序时加一个发起端、只放行支付宝；须先让支付宝接入包支持小程序收银台（{@code my.tradePay}），否则会列出付不了的选项。
     *
     * @param clientType 发起端（web-buyer {@code PaymentClient.of}），为空按电脑浏览器
     */
    public boolean availableOn(String clientType) {
        return switch (clientType == null ? CLIENT_WEB : clientType) {
            case CLIENT_MINIPROGRAM -> this == WECHAT_PAY;
            case CLIENT_APP -> this != ALIPAY && this != WECHAT_PAY;
            case CLIENT_H5 -> this != WECHAT_PAY;
            case CLIENT_WECHAT_H5, CLIENT_WECHAT_WEB -> this != ALIPAY;
            default -> true;
        };
    }

    /**
     * 同上，另看渠道的前端公开参数：手机浏览器的微信支付要渠道报告已开通 H5 支付（{@link #WECHAT_H5_ENABLED} = true，cn-#87）。
     * 微信支付之外的方式与 {@link #availableOn(String)} 相同。
     *
     * @param clientConfig 渠道的前端公开参数（{@code PaymentOptionView.clientConfig}），可为空
     */
    public boolean availableOn(String clientType, Map<String, String> clientConfig) {
        if (needsWechatH5(clientType)) {
            return clientConfig != null && "true".equals(clientConfig.get(WECHAT_H5_ENABLED));
        }
        return availableOn(clientType);
    }

    /** 手机浏览器（不在微信里）用微信支付：只能走 H5 支付。 */
    public boolean needsWechatH5(String clientType) {
        return this == WECHAT_PAY && CLIENT_H5.equals(clientType);
    }

    /** 渠道前端公开参数的键：商户号已开通微信 H5 支付（微信支付接入包 {@code h5-enabled}）。 */
    public static final String WECHAT_H5_ENABLED = "h5Enabled";

    /** 发起端取值与 common {@code ClientHeaders}、web-buyer {@code PaymentClient} 一致（本模块不依赖 Servlet 层）。 */
    private static final String CLIENT_WEB = "web";

    private static final String CLIENT_H5 = "h5";

    private static final String CLIENT_MINIPROGRAM = "miniprogram";

    private static final String CLIENT_APP = "app";

    private static final String CLIENT_WECHAT_H5 = "wechat-h5";

    private static final String CLIENT_WECHAT_WEB = "wechat-web";
}
