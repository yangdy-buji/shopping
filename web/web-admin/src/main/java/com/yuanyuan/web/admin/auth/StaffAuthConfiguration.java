package com.yuanyuan.web.admin.auth;

import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/** 注册员工认证与 Passport 配置，并在 PASSPORT 模式下于启动时校验必填项（缺失即启动失败，而不是登录时才报错）。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({StaffAuthProperties.class, PassportProperties.class})
public class StaffAuthConfiguration {

    @Bean
    StaffAuthStartupCheck staffAuthStartupCheck(StaffAuthProperties auth, PassportProperties passport) {
        check(auth, passport);
        return new StaffAuthStartupCheck();
    }

    static void check(StaffAuthProperties auth, PassportProperties passport) {
        if (auth.staffMode() != StaffMode.PASSPORT) {
            return;
        }
        require(passport.issuer(), "shop.passport.issuer", "PASSPORT_ISSUER", "the Passport OIDC issuer URL");
        // 缺客户端凭证时启动能过、却在每次登录（换令牌）与每轮对账（服务令牌）时失败：同样启动即失败
        require(passport.clientId(), "shop.passport.client-id", "PASSPORT_CLIENT_ID", "the registered client id");
        require(passport.clientSecret(), "shop.passport.client-secret", "PASSPORT_CLIENT_SECRET", "the client secret");
    }

    private static void require(String value, String property, String env, String what) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException("shop.auth.staff-mode=PASSPORT requires " + property + " (env " + env
                    + ") to be set; set it to " + what + ", or use staff-mode=LOCAL");
        }
    }

    /** 标记 Bean，仅用于让校验在容器启动时执行。 */
    static final class StaffAuthStartupCheck {}
}
