package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.web.ClientHeaders;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.user.api.WechatAuthApi;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/**
 * 微信支付的付款人（中国站 C3-1c，cn-#31）：发起端取请求头 X-Client-Type；小程序端按登录用户查其在小程序 AppID 下的 openid
 * （用户模块 {@link WechatAuthApi#openidOf}），交给交易传到支付走 JSAPI。openid 只在服务端查，不取买家请求体；网页与 App 不带 openid，
 * 支付走扫码（Native）。小程序 AppID 与微信支付连接的 appid 须一致（runbook cn-wechatpay）。
 */
@Component
public class WechatPayer {

    private final WechatAuthApi wechatAuth;
    private final WechatConfiguration.WechatProperties props;

    WechatPayer(WechatAuthApi wechatAuth, WechatConfiguration.WechatProperties props) {
        this.wechatAuth = wechatAuth;
        this.props = props;
    }

    /** 卡与 PayPal 原样返回；支付宝补上发起端（接入包据此选电脑 / 手机网站支付，小程序与 App 由支付拒绝，cn-#32）；微信支付另补付款人 openid。 */
    public CheckoutApi.PaymentMethodConfirmation enrich(
            CheckoutApi.PaymentMethodConfirmation c, long userId, HttpServletRequest http) {
        if (c == null || !c.paidInChannel()) {
            return c;
        }
        String client = ClientHeaders.clientType(http);
        if (c.alipay()) {
            return new CheckoutApi.PaymentMethodConfirmation(c.methodType(), null, null, false, null, client);
        }
        String openid = null;
        if (ClientHeaders.MINIPROGRAM.equals(client)) {
            String appId = props.of(ClientHeaders.MINIPROGRAM).appId();
            openid = wechatAuth.openidOf(userId, appId).orElse(null);
        }
        return new CheckoutApi.PaymentMethodConfirmation(c.methodType(), null, null, false, openid, client);
    }
}
