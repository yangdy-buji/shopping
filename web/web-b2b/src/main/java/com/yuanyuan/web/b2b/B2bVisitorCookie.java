package com.yuanyuan.web.b2b;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/** 聊天访客 Cookie（设计 22-B2B 贸易站 §6.3）：HttpOnly、SameSite=Lax、90 天、host-only；值不可预测，库里只存哈希。 */
@Component
class B2bVisitorCookie {

    static final String NAME = "SHOP_B2B_VID";
    static final Duration TTL = Duration.ofDays(90);

    private final boolean secure;

    B2bVisitorCookie(@Value("${shop.security.secure-cookies:true}") boolean secure) {
        this.secure = secure;
    }

    static String read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (NAME.equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }

    ResponseCookie of(String token) {
        return cookie(token, TTL);
    }

    /** 登出时清掉（共用电脑）：凭证在登录时已绑定联系人，留着也只有同一联系人登录才认。 */
    ResponseCookie clear() {
        return cookie("", Duration.ZERO);
    }

    private ResponseCookie cookie(String value, Duration ttl) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/")
                .maxAge(ttl)
                .build();
    }
}
