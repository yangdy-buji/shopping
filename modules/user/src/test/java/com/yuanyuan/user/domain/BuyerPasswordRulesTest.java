package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.domain.BuyerPasswordRules.Problem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 买家密码强度（cn-#88）：长度、字符、字母加数字、不含手机号、不是常见组合。 */
class BuyerPasswordRulesTest {

    static final String PHONE = "+8613800138000";

    @ParameterizedTest
    @ValueSource(strings = {"x7k9m2p4", "Tiger2Lake", "zhang83h1", "my-dog-has-4-legs", "Kd83!mq0"})
    void acceptsPasswordsWithLettersAndDigits(String password) {
        assertThat(BuyerPasswordRules.check(password, PHONE)).isEmpty();
    }

    @Test
    void rejectsWrongLength() {
        assertThat(BuyerPasswordRules.check(null, PHONE)).contains(Problem.LENGTH);
        assertThat(BuyerPasswordRules.check("x7k9m2p", PHONE)).contains(Problem.LENGTH);
        assertThat(BuyerPasswordRules.check("x7k9m2p4".repeat(8), PHONE)).isEmpty();
        assertThat(BuyerPasswordRules.check("x7k9m2p4".repeat(8) + "a", PHONE)).contains(Problem.LENGTH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"x7k9 m2p4", "密码x7k9m2p4", "x7k9m2p4\t"})
    void rejectsSpacesAndNonAscii(String password) {
        assertThat(BuyerPasswordRules.check(password, PHONE)).contains(Problem.CHARACTERS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"83920174", "tigerlake", "tiger-lake!"})
    void requiresBothLettersAndDigits(String password) {
        assertThat(BuyerPasswordRules.check(password, PHONE)).contains(Problem.LETTER_AND_DIGIT);
    }

    @Test
    void rejectsThePhoneNumber() {
        assertThat(BuyerPasswordRules.check("wx13800138000", PHONE)).contains(Problem.CONTAINS_PHONE);
        assertThat(BuyerPasswordRules.check("wxkd13800138000", null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "abc12345",
                "a1234567",
                "Password1",
                "password123!",
                "qwer1234",
                "aaa11111",
                "woaini1314",
                "1qaz2wsx",
                "a1b2c3d4",
                "P@ssw0rd",
                "987654321a",
                "admin888",
            })
    void rejectsCommonPasswords(String password) {
        assertThat(BuyerPasswordRules.check(password, PHONE)).contains(Problem.TOO_COMMON);
    }
}
