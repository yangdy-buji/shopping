package com.yuanyuan.config.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 运行参数按类型校验与敏感值掩码（一期收尾切片 F，变更 iteration-4 #396）。 */
class ConfigValuesTest {

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource(
            delimiter = '|',
            value = {
                "INT      | 2            | 2",
                "INT      | ' 15 '       | 15",
                "LONG     | 9000000000   | 9000000000",
                "BOOL     | true         | true",
                "BOOL     | FALSE        | false",
                "DURATION | P7D          | P7D",
                "DURATION | pt30m        | PT30M",
                "JSON     | '{\"a\":1}'  | '{\"a\":1}'",
                "JSON     | '[1, 2]'     | '[1, 2]'",
                "STRING   | ' 500.00 '   | 500.00",
            })
    void acceptsValuesOfTheRegisteredType(String type, String value, String expected) {
        assertThat(ConfigValues.invalidReason(type, value)).isNull();
        assertThat(ConfigValues.normalize(type, value)).isEqualTo(expected);
    }

    @Test
    void phoneListAcceptsMainlandAndInternationalNumbersOnly() {
        assertThat(ConfigValues.phoneList(" ")).isTrue();
        assertThat(ConfigValues.phoneList("13800138000， +8613900139000;13700137000"))
                .isTrue();
        assertThat(ConfigValues.phoneList("13800138000,1380013800")).isFalse();
        assertThat(ConfigValues.phoneList("someone@example.test")).isFalse();
    }

    @Test
    void emptyStringIsAllowedForStrings() {
        assertThat(ConfigValues.invalidReason("STRING", "")).isNull();
        assertThat(ConfigValues.normalize("STRING", "")).isEmpty();
        assertThat(ConfigValues.invalidReason("INT", "")).isNotNull();
    }

    @ParameterizedTest(name = "{0} {1} 不合法")
    @CsvSource(
            delimiter = '|',
            value = {
                "INT      | 2.5",
                "INT      | 99999999999",
                "LONG     | abc",
                "BOOL     | yes",
                "DURATION | 7 days",
                "JSON     | '{a:1'",
                "UNKNOWN  | x",
            })
    void rejectsValuesOfAnotherType(String type, String value) {
        assertThat(ConfigValues.invalidReason(type, value)).isNotNull();
    }

    @Test
    void jsonWithTrailingContentIsRejected() {
        assertThat(ConfigValues.invalidReason("JSON", "{\"a\":1} x")).isEqualTo("json");
        assertThat(ConfigValues.invalidRules("{\"percentage\":10} {}")).isEqualTo("rules");
    }

    @Test
    void nullAndTooLongValuesAreRejected() {
        assertThat(ConfigValues.invalidReason("STRING", null)).isNotNull();
        assertThat(ConfigValues.invalidReason("STRING", "x".repeat(2049))).isNotNull();
        assertThat(ConfigValues.invalidReason("STRING", "x".repeat(2048))).isNull();
    }

    @Test
    void secretLookingKeysAreMasked() {
        assertThat(ConfigValues.sensitive("channel.stripe.secret")).isTrue();
        assertThat(ConfigValues.sensitive("x.api-key")).isTrue();
        assertThat(ConfigValues.sensitive("mail.password")).isTrue();
        assertThat(ConfigValues.sensitive("auth.token-ttl")).isTrue();
        assertThat(ConfigValues.sensitive("trade.address-change.max")).isFalse();
        assertThat(ConfigValues.sensitive("web.ga4.measurement-id")).isFalse();
        assertThat(ConfigValues.mask("value-abcdef1234")).isEqualTo("****1234");
        assertThat(ConfigValues.mask("abcdef")).isEqualTo("****");
        assertThat(ConfigValues.mask(null)).isNull();
    }

    @Test
    void flagRulesMustParseAsAFlagRule() {
        assertThat(ConfigValues.invalidRules(null)).isNull();
        assertThat(ConfigValues.invalidRules("  ")).isNull();
        assertThat(ConfigValues.invalidRules("{\"envs\":[\"prod\"],\"percentage\":20}"))
                .isNull();
        assertThat(ConfigValues.invalidRules("{\"percentage\":120}")).isNotNull();
        assertThat(ConfigValues.invalidRules("{\"unknown\":1}")).isNotNull();
        assertThat(ConfigValues.invalidRules("not json")).isNotNull();
    }

    @org.junit.jupiter.api.Test
    void decimalRejectsWhatWouldBreakMoneyAndRatesAtRuntime() {
        org.assertj.core.api.Assertions.assertThat(ConfigValues.invalidReason("DECIMAL", "10.00"))
                .isNull();
        org.assertj.core.api.Assertions.assertThat(ConfigValues.invalidReason("DECIMAL", " 0.5 "))
                .isNull();
        org.assertj.core.api.Assertions.assertThat(ConfigValues.invalidReason("DECIMAL", "$10"))
                .isEqualTo("number");
        org.assertj.core.api.Assertions.assertThat(ConfigValues.invalidReason("DECIMAL", "-1"))
                .isEqualTo("number");
        org.assertj.core.api.Assertions.assertThat(ConfigValues.invalidReason("DECIMAL", ""))
                .isEqualTo("number");
    }
}
