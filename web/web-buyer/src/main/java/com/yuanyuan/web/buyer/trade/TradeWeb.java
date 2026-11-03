package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.web.buyer.page.CheckoutPageAssembler;
import com.yuanyuan.web.buyer.page.ComponentProvider;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * 买家交易接口的公共处理：游客购物车令牌（第一方 Cookie SHOP_CART，30 天，HttpOnly）、登录后惰性合并游客购物车（OTP 与社交登录都会建会话，
 * 在购物车 / 结算接口首次带着游客令牌访问时合并并清除 Cookie）、设备 id（SHOP_DID）、错误详情中的最新结算结果转为页面组件树。
 */
@Component
class TradeWeb {

    static final String CART_COOKIE = "SHOP_CART";
    static final String DEVICE_COOKIE = "SHOP_DID";
    private static final Duration CART_TTL = Duration.ofDays(30);

    private final CartApi carts;
    private final CheckoutPageAssembler checkoutPages;
    private final boolean secureCookies;

    TradeWeb(
            CartApi carts,
            CheckoutPageAssembler checkoutPages,
            @Value("${shop.security.secure-cookies:true}") boolean secureCookies) {
        this.carts = carts;
        this.checkoutPages = checkoutPages;
        this.secureCookies = secureCookies;
    }

    static Optional<String> cookie(HttpServletRequest http, String name) {
        if (http.getCookies() == null) {
            return Optional.empty();
        }
        for (Cookie c : http.getCookies()) {
            if (name.equals(c.getName())
                    && c.getValue() != null
                    && !c.getValue().isBlank()) {
                return Optional.of(c.getValue());
            }
        }
        return Optional.empty();
    }

    static Long buyerId(HttpServletRequest http) {
        return Auth.current(http)
                .filter(SessionPrincipal::isBuyer)
                .map(SessionPrincipal::accountId)
                .orElse(null);
    }

    static String deviceId(HttpServletRequest http) {
        return cookie(http, DEVICE_COOKIE).orElse(null);
    }

    /**
     * 购物车主人：登录用户（带游客令牌时先合并再清除 Cookie）；游客用 Cookie 令牌，create 为 true 且没有令牌时签发新令牌。
     * 返回空表示游客且无令牌（只读请求返回空购物车）。
     */
    Optional<CartApi.CartOwner> owner(HttpServletRequest http, HttpServletResponse res, boolean create) {
        Long userId = buyerId(http);
        Optional<String> guest = cookie(http, CART_COOKIE);
        if (userId != null) {
            if (guest.isPresent()) {
                carts.mergeGuest(userId, guest.get());
                clear(res);
            }
            return Optional.of(new CartApi.CartOwner(userId, null));
        }
        if (guest.isPresent()) {
            return Optional.of(new CartApi.CartOwner(null, guest.get()));
        }
        if (!create) {
            return Optional.empty();
        }
        String token = Hashes.randomToken(24);
        res.addHeader(
                "Set-Cookie",
                ResponseCookie.from(CART_COOKIE, token)
                        .path("/")
                        .httpOnly(true)
                        .secure(secureCookies)
                        .sameSite("Lax")
                        .maxAge(CART_TTL)
                        .build()
                        .toString());
        return Optional.of(new CartApi.CartOwner(null, token));
    }

    private void clear(HttpServletResponse res) {
        res.addHeader(
                "Set-Cookie",
                ResponseCookie.from(CART_COOKIE, "")
                        .path("/")
                        .httpOnly(true)
                        .secure(secureCookies)
                        .sameSite("Lax")
                        .maxAge(0)
                        .build()
                        .toString());
    }

    /**
     * 错误详情里的最新结算结果（CHECKOUT_VERSION_CONFLICT、TRADE_PRICE_CHANGED）转为组件树，前端直接重渲染；
     * TRADE_SUBMIT_BLOCKED 的 details.reason 按 reasonKey 本地化（提示文案 I18N 第二阶段 · 交易 iteration-4 #291），
     * reasonKey / reasonArgs 是内部字段，不下发。
     */
    BizException withPage(BizException e, long userId) {
        Object reasonKey = e.details().get("reasonKey");
        if (reasonKey instanceof String key) {
            Map<String, Object> details = new LinkedHashMap<>(e.details());
            details.remove("reasonKey");
            Object args = details.remove("reasonArgs");
            List<String> list =
                    args instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
            Object fallback = details.get("reason");
            details.put(
                    "reason",
                    checkoutPages.text(
                            key, list, fallback == null ? null : fallback.toString(), ShopMessages.currentLocale()));
            return e.withDetails(details);
        }
        Object latest = e.details().get("latest");
        if (!(latest instanceof CheckoutApi.CheckoutResult r)) {
            return e;
        }
        Map<String, Object> details = new LinkedHashMap<>(e.details());
        details.put(
                "latest",
                checkoutPages.assemble(
                        r,
                        new ComponentProvider.PageContext(
                                userId, ShopMessages.currentLocale().toLanguageTag(), Map.of())));
        // 保留错误码、文案 key 与参数（全局异常处理器按 Locale 解析 message）
        return e.withDetails(details);
    }
}
