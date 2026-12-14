package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.web.ClientHeaders;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;

/**
 * 付款用的发起端：在 {@link ClientHeaders#clientType} 之上区分微信内置浏览器（User-Agent 含 {@code MicroMessenger}），手机上为
 * {@code wechat-h5}、电脑版微信里为 {@code wechat-web}。收银台列表与发起付款都用它取发起端，交给 {@code PaymentMethodType.availableOn}
 * 判定——列出来的就付得了：微信内置浏览器不放行支付宝收银台；微信支付扫码不支持长按识别与相册识别，手机上扫不了自己的屏幕。
 */
public final class PaymentClient {

    /** 手机上的微信内置浏览器（买家站带 {@code X-Client-Type: h5}）。 */
    public static final String WECHAT_H5 = "wechat-h5";

    /** 电脑版微信里的浏览器。 */
    public static final String WECHAT_WEB = "wechat-web";

    private PaymentClient() {}

    /** {@code miniprogram} / {@code app} / {@code wechat-h5} / {@code wechat-web} / {@code h5} / {@code web}。 */
    public static String of(HttpServletRequest http) {
        String client = ClientHeaders.clientType(http);
        if (ClientHeaders.nativeClient(http)) {
            return client;
        }
        String ua = http.getHeader("User-Agent");
        if (ua == null || !ua.toLowerCase(Locale.ROOT).contains("micromessenger")) {
            return client;
        }
        return ClientHeaders.H5.equals(client) ? WECHAT_H5 : WECHAT_WEB;
    }
}
