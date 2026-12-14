package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoginMethodsTest {

    @Test
    void listsAndEnforcesTheConfiguredMethods() {
        LoginMethods m = new LoginMethods(List.of(" Phone-OTP ", "phone-otp"));
        assertThat(m.enabled()).containsExactly("phone-otp");
        m.require(LoginMethods.PHONE_OTP);
        assertThatThrownBy(() -> m.require(LoginMethods.EMAIL_OTP))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AUTH_LOGIN_METHOD_DISABLED"));
        assertThatThrownBy(() -> m.require("google")).isInstanceOf(BizException.class);
    }

    /** 中国站注册须勾选协议与年龄（cn-#63）；美国站缺省不要求。 */
    @Test
    void signUpAgreementIsRequiredOnlyWhenConfigured() {
        LoginMethods us = new LoginMethods(List.of("email-otp"));
        assertThat(us.signUpAgreementRequired()).isFalse();
        us.requireSignUpAgreement(null);
        LoginMethods cn = new LoginMethods(List.of("phone-otp"), true);
        assertThat(cn.signUpAgreementRequired()).isTrue();
        cn.requireSignUpAgreement(true);
        assertThatThrownBy(() -> cn.requireSignUpAgreement(null))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AUTH_SIGNUP_AGREEMENT_REQUIRED"));
        assertThatThrownBy(() -> cn.requireSignUpAgreement(false)).isInstanceOf(BizException.class);
    }

    @Test
    void unknownOrEmptyConfigFailsAtStartup() {
        assertThatThrownBy(() -> new LoginMethods(List.of("email-otp", "fax")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fax");
        assertThatThrownBy(() -> new LoginMethods(List.of(" "))).isInstanceOf(IllegalStateException.class);
    }
}
