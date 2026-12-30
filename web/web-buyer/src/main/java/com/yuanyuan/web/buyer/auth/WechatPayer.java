package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.web.ClientHeaders;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.user.api.WechatAuthApi;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Component;

/**
 * 微信支付的付款人（中国站 C3-1c，cn-#31；公众号 JSAPI，cn-#68）：发起端取 {@link PaymentClient#of}，按登录用户查其在该端 AppID 下的
 * openid（用户模块 {@link WechatAuthApi#openidOf}），交给交易传到支付走 JSAPI。openid 只在服务端查，不取买家请求体。
 *
 * <ul>
 *   <li>小程序：小程序 AppID 下的 openid——本会话用手机号加密码登录时记下的优先（cn-#156，不绑账号），否则取账号上的；
 *       小程序 AppID 与微信支付连接的 {@code appid} 须一致（runbook cn-wechatpay）。
 *   <li>手机微信内置浏览器（{@code wechat-h5}）：公众号 AppID 下的 openid——用公众号网页授权登录过的取账号上的，否则取本会话里微信静默授权
 *       （{@code snsapi_base}，{@code GET /auth/wechat/payer}）得到的。公众号 AppID 与微信支付连接的 {@code oa-appid} 须一致。
 *   <li>其余发起端不带 openid，微信支付走扫码（Native）。
 * </ul>
 */
@Component
public class WechatPayer {

    /** 会话里静默授权得到的公众号 openid（只作付款人，不绑账号、不登录）。 */
    static final String PAYER_ATTR = "shop.wechat.payer";

    /** 小程序里用密码登录时的 openid（只作付款人，不绑账号，cn-#156）。 */
    static final String MINIPROGRAM_PAYER_ATTR = "shop.wechat.miniprogram-payer";

    /** 公众号 openid 的静默授权入口（{@link WechatLoginController}）。 */
    public static final String PAYER_AUTH_PATH = "/api/buyer/v1/auth/wechat/payer";

    /** 手机微信内置浏览器里的付款人状态。 */
    public enum OfficialAccountPayer {
        /** 有公众号 openid，可直接 JSAPI 付款。 */
        READY,
        /** 公众号已配置，但还没有 openid：先静默授权（{@link #PAYER_AUTH_PATH}）。 */
        NEEDS_AUTH,
        /** 没配公众号（AppID 与密钥）：这个发起端付不了微信支付。 */
        UNAVAILABLE
    }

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
        String client = PaymentClient.of(http);
        if (c.alipay()) {
            return new CheckoutApi.PaymentMethodConfirmation(c.methodType(), null, null, false, null, client);
        }
        String openid = null;
        if (ClientHeaders.MINIPROGRAM.equals(client)) {
            openid = miniprogramOpenid(userId, http);
        } else if (PaymentClient.WECHAT_H5.equals(client)) {
            openid = officialAccountOpenid(userId, http);
        }
        return new CheckoutApi.PaymentMethodConfirmation(c.methodType(), null, null, false, openid, client);
    }

    /** 公众号（AppID 与密钥）是否已配置：没配时手机微信内置浏览器付不了微信支付。 */
    public boolean officialAccountConfigured() {
        return props.of(ClientHeaders.H5).enabled();
    }

    /** 收银台用：手机微信内置浏览器里微信支付能否直接付、要先授权，还是付不了。 */
    public OfficialAccountPayer officialAccountPayer(long userId, HttpServletRequest http) {
        if (!props.of(ClientHeaders.H5).enabled()) {
            return OfficialAccountPayer.UNAVAILABLE;
        }
        return officialAccountOpenid(userId, http) == null
                ? OfficialAccountPayer.NEEDS_AUTH
                : OfficialAccountPayer.READY;
    }

    /** 记下本会话静默授权得到的公众号 openid。 */
    static void rememberPayer(HttpServletRequest http, String openid) {
        http.getSession(true).setAttribute(PAYER_ATTR, openid);
    }

    /** 小程序密码登录用的绑定令牌换 openid；令牌过期时拒绝，客户端重新取。 */
    String pendingMiniprogramOpenid(String bindToken) {
        return wechatAuth.pendingOpenid(
                bindToken, props.of(ClientHeaders.MINIPROGRAM).appId());
    }

    /** 记下本会话小程序密码登录的 openid。 */
    static void rememberMiniprogramPayer(HttpServletRequest http, String openid) {
        http.getSession(true).setAttribute(MINIPROGRAM_PAYER_ATTR, openid);
    }

    private String miniprogramOpenid(long userId, HttpServletRequest http) {
        String remembered = sessionValue(http, MINIPROGRAM_PAYER_ATTR);
        return remembered != null
                ? remembered
                : wechatAuth
                        .openidOf(userId, props.of(ClientHeaders.MINIPROGRAM).appId())
                        .orElse(null);
    }

    private String officialAccountOpenid(long userId, HttpServletRequest http) {
        WechatConfiguration.WechatProperties.App h5 = props.of(ClientHeaders.H5);
        if (!h5.enabled()) {
            return null;
        }
        String openid = wechatAuth.openidOf(userId, h5.appId()).orElse(null);
        if (openid != null) {
            return openid;
        }
        return sessionValue(http, PAYER_ATTR);
    }

    private static String sessionValue(HttpServletRequest http, String name) {
        HttpSession session = http.getSession(false);
        Object v = session == null ? null : session.getAttribute(name);
        return v instanceof String s && !s.isBlank() ? s : null;
    }
}
