package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.crypto.Hashes;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * 第三方登录的浏览器绑定（全局 review 2026-12-19 S-02）：发起授权时下发 HttpOnly Cookie（值为 state 的哈希），回调时以常量时间核对，
 * 不一致或缺失即拒绝并清除。state 只存在 Redis 时，别人把自己的 {@code code + state} 回调链接发给买家点开，就能让买家登录成攻击者的账号，
 * 或把攻击者的微信 openid 记成付款人（登录 CSRF、授权码注入）；有了绑定，回调只在发起授权的那个浏览器里有效。
 *
 * <p>Apple 以跨站 form_post 回调，SameSite=Lax 的 Cookie 不会随之发送：这类回调的绑定 Cookie 用 SameSite=None（须 Secure）。
 * 未启用安全 Cookie 的环境（本机、dev 的 http）退回 Lax，那里的模拟身份提供方与站点同站，Cookie 照常带上。
 * 同一浏览器同时发起两次同类登录时，先发起的那次会因 Cookie 被覆盖而失败，重新登录即可（与后台 Passport 登录一致）。
 */
@Component
class OidcBrowserBinding {

    /** 社交登录（Google、Apple）。 */
    static final String SOCIAL_COOKIE = "SHOP_OIDC_BIND";
    /** 微信网页授权（登录与付款人静默授权）。 */
    static final String WECHAT_COOKIE = "SHOP_WX_BIND";
    /** 支付宝网页授权（登录与账户页绑定，cn-#122）。 */
    static final String ALIPAY_COOKIE = "SHOP_ALI_BIND";

    /** 微信网站应用扫码（登录与账户页绑定，cn-#129）。 */
    static final String WECHAT_WEB_COOKIE = "SHOP_WXW_BIND";

    /** 只发往登录接口；与授权状态同寿。 */
    static final String PATH = "/api/buyer/v1/auth";

    static final Duration TTL = Duration.ofMinutes(10);

    private final boolean secure;

    OidcBrowserBinding(@Value("${shop.security.secure-cookies:true}") boolean secure) {
        this.secure = secure;
    }

    /** 发起授权时调用。 */
    void issue(HttpServletResponse res, String cookie, String state, boolean crossSitePost) {
        write(res, cookie, value(state), TTL, crossSitePost);
    }

    /** 回调时调用：核对并清除（一次性）；state 为空、Cookie 缺失或不一致都返回 false。 */
    boolean verify(
            HttpServletRequest http, HttpServletResponse res, String cookie, String state, boolean crossSitePost) {
        String presented = read(http, cookie);
        write(res, cookie, "", Duration.ZERO, crossSitePost);
        return state != null && presented != null && Hashes.constantTimeEquals(presented, value(state));
    }

    static String value(String state) {
        return Hashes.sha256Hex("oidc-bind:" + state);
    }

    private void write(HttpServletResponse res, String name, String value, Duration maxAge, boolean crossSitePost) {
        res.addHeader(
                "Set-Cookie",
                ResponseCookie.from(name, value)
                        .path(PATH)
                        .httpOnly(true)
                        .secure(secure)
                        .sameSite(crossSitePost && secure ? "None" : "Lax")
                        .maxAge(maxAge)
                        .build()
                        .toString());
    }

    private static String read(HttpServletRequest http, String name) {
        if (http.getCookies() == null) {
            return null;
        }
        for (Cookie c : http.getCookies()) {
            if (name.equals(c.getName()) && !c.getValue().isBlank()) {
                return c.getValue();
            }
        }
        return null;
    }
}
