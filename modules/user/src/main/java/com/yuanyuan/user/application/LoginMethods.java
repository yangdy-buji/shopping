package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.UserError;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 本站点开放的买家登录方式（站点参数 {@code shop.auth.login-methods}，中国站 cn-#12、cn-#27）：站点设置接口下发给页面的列表与接口执行用同一份判定，
 * 页面不显示的方式接口也拒绝（{@link UserError#AUTH_LOGIN_METHOD_DISABLED}）。缺省 {@code email-otp,google,apple}（美国站不变），
 * 中国站 {@code password,phone-otp,wechat,alipay,passkey}（微信登录 cn-#28，密码登录 cn-#97，支付宝登录 cn-#122，通行密钥 cn-#152）。写了不认识的方式启动失败。
 */
@Component
class LoginMethods {

    static final String EMAIL_OTP = "email-otp";
    static final String PHONE_OTP = "phone-otp";
    /** 手机号 + 密码（cn-#97）：打开后注册与登录分开，短信验证码只登录、不再顺带注册。 */
    static final String PASSWORD = "password";

    static final String GOOGLE = "google";
    static final String APPLE = "apple";
    static final String WECHAT = "wechat";
    /** 支付宝网页授权登录（cn-#122）。 */
    static final String ALIPAY = "alipay";

    /** 通行密钥（指纹 / 面容，cn-#152）：只能登录已有账号，不能注册。 */
    static final String PASSKEY = "passkey";

    private static final Set<String> KNOWN =
            Set.of(EMAIL_OTP, PHONE_OTP, PASSWORD, GOOGLE, APPLE, WECHAT, ALIPAY, PASSKEY);

    private final List<String> enabled;
    private final boolean signUpAgreementRequired;

    /** 不要求注册同意勾选（单元测试与美国站缺省）。 */
    LoginMethods(List<String> configured) {
        this(configured, false);
    }

    /**
     * @param signUpAgreementRequired 新注册须勾选同意（站点参数 {@code shop.auth.signup-agreement-required}，中国站 true，cn-#63）：
     *     “已阅读并同意《用户协议》《隐私政策》，并确认已年满十四周岁”；没勾选的不建账号（已有账号登录不受影响）
     */
    @Autowired
    LoginMethods(
            @Value("${shop.auth.login-methods:email-otp,google,apple}") List<String> configured,
            @Value("${shop.auth.signup-agreement-required:false}") boolean signUpAgreementRequired) {
        this.signUpAgreementRequired = signUpAgreementRequired;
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

    boolean signUpAgreementRequired() {
        return signUpAgreementRequired;
    }

    /** 将要新建账号时校验注册同意（cn-#63）；站点不要求时不校验。 */
    void requireSignUpAgreement(Boolean accepted) {
        if (signUpAgreementRequired && !Boolean.TRUE.equals(accepted)) {
            throw new BizException(UserError.AUTH_SIGNUP_AGREEMENT_REQUIRED);
        }
    }

    void require(String method) {
        if (!isEnabled(method)) {
            throw new BizException(UserError.AUTH_LOGIN_METHOD_DISABLED);
        }
    }
}
