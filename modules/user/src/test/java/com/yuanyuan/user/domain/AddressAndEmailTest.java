package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.BuyerApi.Address;
import org.junit.jupiter.api.Test;

class AddressAndEmailTest {

    @Test
    void sameAddressWrittenDifferentlyHashesTheSame() {
        Address a = new Address(
                "Ann", "+14155550101", "US", "CA", "San Francisco", "123 Main Street", "Apartment 4", "94105-1234");
        Address b = new Address("Bob", "+14155550199", "us", "ca", "san francisco", "123 MAIN ST.", "apt 4", "94105");
        assertThat(AddressNormalizer.normalizedHash(a)).isEqualTo(AddressNormalizer.normalizedHash(b));
        Address c = new Address(
                "Ann", "+14155550101", "US", "CA", "San Francisco", "125 Main Street", "Apartment 4", "94105");
        assertThat(AddressNormalizer.normalizedHash(c)).isNotEqualTo(AddressNormalizer.normalizedHash(a));
    }

    @Test
    void emailNormalizeValidateMask() {
        assertThat(EmailAddresses.normalize("  Jane.Doe@Example.COM ")).isEqualTo("jane.doe@example.com");
        assertThat(EmailAddresses.isValid("jane@example.com")).isTrue();
        assertThat(EmailAddresses.isValid("jane@")).isFalse();
        assertThat(EmailAddresses.isValid(null)).isFalse();
        assertThat(EmailAddresses.mask("jane@example.com")).isEqualTo("j***@example.com");
        assertThat(EmailAddresses.mask("bad")).isEqualTo("***");
    }

    @Test
    void deviceLabelAndIpRegion() {
        assertThat(
                        DeviceLabels.from(
                                "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15"))
                .isEqualTo("Safari on macOS");
        assertThat(DeviceLabels.from(
                        "Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/130.0 Safari/537.36 Edg/130.0"))
                .isEqualTo("Edge on Windows");
        assertThat(DeviceLabels.from(null)).isEqualTo("Unknown device");
        // 中国站中文（cn-#76）
        assertThat(DeviceLabels.from("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/130 Safari/537", true))
                .isEqualTo("Chrome（macOS）");
        assertThat(DeviceLabels.from("curl/8", true)).isEqualTo("浏览器（未知系统）");
        assertThat(DeviceLabels.from(" ", true)).isEqualTo("未知设备");
        assertThat(DeviceLabels.ipRegion("203.0.113.42")).isEqualTo("203.0.113.0/24");
        assertThat(DeviceLabels.ipRegion("2001:db8:85a3:8d3:1319:8a2e:370:7348"))
                .isEqualTo("2001:db8:85a3:8d3::/64");
    }
}
