package com.yuanyuan.common.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;

class PrivateAddressesTest {

    private static boolean priv(String ip) throws Exception {
        return PrivateAddresses.isPrivate(InetAddress.getByName(ip));
    }

    @Test
    void privateAndReservedRangesAreBlocked() throws Exception {
        for (String ip : new String[] {
            "127.0.0.1",
            "10.1.2.3",
            "172.16.0.1",
            "192.168.1.1",
            "169.254.169.254",
            "100.64.0.1",
            "100.127.255.255",
            "0.0.0.0",
            "192.0.0.8",
            "198.18.0.1",
            "240.0.0.1",
            "224.0.0.1",
            "::1",
            "fd00::1",
            "fe80::1",
            "64:ff9b::a00:1"
        }) {
            assertThat(priv(ip)).as(ip).isTrue();
        }
    }

    @Test
    void publicAddressesPass() throws Exception {
        for (String ip : new String[] {"8.8.8.8", "100.128.0.1", "198.20.0.1", "2001:4860:4860::8888"}) {
            assertThat(priv(ip)).as(ip).isFalse();
        }
    }

    @Test
    void blankOrUnresolvableHostsCountAsPrivate() {
        assertThat(PrivateAddresses.resolvesToPrivate("")).isTrue();
        assertThat(PrivateAddresses.resolvesToPrivate("localhost")).isTrue();
        assertThat(PrivateAddresses.resolvesToPrivate("no-such-host.invalid")).isTrue();
    }
}
