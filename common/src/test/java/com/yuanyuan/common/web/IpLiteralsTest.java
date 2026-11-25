package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IpLiteralsTest {

    @Test
    void canonicalizesLiterals() {
        assertThat(IpLiterals.canonical(" 203.0.113.7 ")).contains("203.0.113.7");
        assertThat(IpLiterals.canonical("2001:DB8::1")).contains("2001:db8:0:0:0:0:0:1");
        assertThat(IpLiterals.canonical("2001:db8:0:0::1")).contains("2001:db8:0:0:0:0:0:1");
        assertThat(IpLiterals.canonical("::ffff:203.0.113.7")).contains("203.0.113.7");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "localhost",
                "example.com",
                "203.0.113",
                "203.0.113.256",
                "203.0.113.7:80",
                "[2001:db8::1]",
                "fe80::1%eth0",
                "203.0.113.7, 198.51.100.1",
                "2001:db8:::1",
                ".:1",
                "..:x",
                "..:1"
            })
    void rejectsAnythingElse(String value) {
        assertThat(IpLiterals.canonical(value)).isEmpty();
    }

    /** 首字符不是十六进制位或冒号的，getByName 会当主机名查 DNS，必须在形状上就拦下。 */
    @ParameterizedTest
    @ValueSource(strings = {".:1", "..:x", "..:1", ".1:", "g::1"})
    void neverReachesNameResolution(String value) {
        assertThat(TrustedProxyFilter.IPV6.matcher(value).matches()).isFalse();
        assertThat(TrustedProxyFilter.literal(value)).isNull();
    }

    @Test
    void nullIsEmpty() {
        assertThat(IpLiterals.canonical(null)).isEmpty();
    }
}
