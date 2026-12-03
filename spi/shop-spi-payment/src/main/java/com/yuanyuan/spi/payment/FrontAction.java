package com.yuanyuan.spi.payment;

/**
 * 前端动作：Stripe 为 CLIENT_SECRET（3DS 时前端 handleNextAction），跳转类渠道为 REDIRECT_URL。
 *
 * <p>契约 1.1（中国站 cn-#7）：{@code WECHAT_JSAPI} 的 value 是小程序 / 公众号 {@code wx.requestPayment} 参数包（JSON：timeStamp、nonceStr、
 * package、signType、paySign）；{@code QR_CODE} 的 value 是 Native 扫码链接（code_url，前端自己画码）；{@code APP_PARAMS} 的 value 是
 * App 支付参数包（JSON）。都是前端凭据，不进日志。
 */
public record FrontAction(Type type, String value) {

    public enum Type {
        CLIENT_SECRET,
        REDIRECT_URL,
        NONE,
        WECHAT_JSAPI,
        QR_CODE,
        APP_PARAMS
    }

    public static FrontAction none() {
        return new FrontAction(Type.NONE, null);
    }

    /** client secret 是前端凭据，不进日志。 */
    @Override
    public String toString() {
        return "FrontAction[type=" + type + ", value=" + (value == null ? null : "***") + "]";
    }
}
