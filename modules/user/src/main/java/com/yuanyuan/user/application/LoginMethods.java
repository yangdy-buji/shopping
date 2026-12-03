package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.UserError;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 本站点开放的买家登录方式（站点参数 {@code shop.auth.login-methods}，中国站 cn-#12、cn-#27）：站点设置接口下发给页面的列表与接口执行用同一份判定，
 * 页面不显示的方式接口也拒绝（{@link UserError#AUTH_LOGIN_METHOD_DISABLED}）。缺省 {@code email-otp,google,apple}（美国站不变），
 * 中国站 {@code phone-otp,wechat}（微信登录 cn-#28）。写了不认识的方式启动失败。
 */
@Component
class LoginMethods {

    static final String EMAIL_OTP = "email-otp";
    static final String PHONE_OTP = "phone-otp";
    static final String GOOGLE = "google";
    static final String APPLE = "apple";
    static final String WECHAT = "wechat";

    private static final Set<String> KNOWN = Set.of(EMAIL_OTP, PHONE_OTP, GOOGLE, APPLE, WECHAT);

    private final List<String> enabled;

    LoginMethods(@Value("${shop.auth.login-methods:email-otp,google,apple}") List<String> configured) {
        List<String> m = configured.stream()
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        for (String s : m) {
            if (!KNOWN.contains(s)) {
                throw new IllegalStateException(
                        "shop.auth.login-methods: unknown login method '" + s + "' (known: " + KNOWN + ")");
            }
        }
        if (m.isEmpty()) {
            throw new IllegalStateException("shop.auth.login-methods must list at least one login method");
        }
        this.enabled = m;
    }

    List<String> enabled() {
        return enabled;
    }

    boolean isEnabled(String method) {
        return enabled.contains(method);
    }

    void require(String method) {
        if (!isEnabled(method)) {
            throw new BizException(UserError.AUTH_LOGIN_METHOD_DISABLED);
        }
    }
}
