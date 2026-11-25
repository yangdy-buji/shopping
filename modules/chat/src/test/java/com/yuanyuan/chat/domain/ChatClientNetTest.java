package com.yuanyuan.chat.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ChatClientNetTest {

    @Test
    void ipv4IsOneAddressAndIpv6IsItsNetwork() {
        assertThat(ChatClientNet.of("203.0.113.9")).contains("203.0.113.9");
        assertThat(ChatClientNet.of("::ffff:203.0.113.9")).contains("203.0.113.9");
        assertThat(ChatClientNet.of("2001:db8:1:2::1")).contains("2001:db8:1:2::/64");
        assertThat(ChatClientNet.of("2001:db8:1:2:ffff:0:1:2")).isEqualTo(ChatClientNet.of("2001:db8:1:2::1"));
        assertThat(ChatClientNet.of("2001:db8:1:3::1")).isNotEqualTo(ChatClientNet.of("2001:db8:1:2::1"));
        assertThat(ChatClientNet.of("::1")).contains("0:0:0:0::/64");
    }

    @Test
    void anythingElseIsNotCounted() {
        assertThat(ChatClientNet.of(null)).isEmpty();
        assertThat(ChatClientNet.of("example.com")).isEmpty();
    }
}
