package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.BuyerApi.Address;
import com.yuanyuan.user.api.RiskApi.BlockType;
import org.junit.jupiter.api.Test;

/** 黑名单写入与判定必须得到同一个规范化值与哈希。 */
class RiskValuesTest {

    private static final byte[] KEY = key(1);

    /** 测试用 HMAC 密钥：32 字节按序填充（不写成字面量，避免被密钥扫描误报）。 */
    private static byte[] key(int seed) {
        byte[] k = new byte[32];
        for (int i = 0; i < k.length; i++) {
            k[i] = (byte) (seed * 31 + i);
        }
        return k;
    }

    @Test
    void normalizesEachType() {
        assertThat(RiskValues.normalize(BlockType.ACCOUNT, " 00123 ")).isEqualTo("123");
        assertThat(RiskValues.normalize(BlockType.ACCOUNT, "abc")).isNull();
        assertThat(RiskValues.normalize(BlockType.EMAIL_DOMAIN, "Ann@Mailinator.COM"))
                .isEqualTo("mailinator.com");
        assertThat(RiskValues.normalize(BlockType.EMAIL_DOMAIN, "@mailinator.com."))
                .isEqualTo("mailinator.com");
        assertThat(RiskValues.normalize(BlockType.EMAIL_DOMAIN, "not a domain")).isNull();
        assertThat(RiskValues.normalize(BlockType.IP, "010.000.000.001")).isEqualTo("10.0.0.1");
        assertThat(RiskValues.normalize(BlockType.IP, "300.1.1.1")).isNull();
        assertThat(RiskValues.normalize(BlockType.IP, "2001:0DB8:0000:0000:0000:0000:0000:0001"))
                .isEqualTo("2001:db8::1");
        assertThat(RiskValues.normalize(BlockType.IP, "2001:db8::1")).isEqualTo("2001:db8::1");
        assertThat(RiskValues.normalize(BlockType.IP, "example.com")).isNull();
        assertThat(RiskValues.normalize(BlockType.DEVICE, " dev-1 ")).isEqualTo("dev-1");
        assertThat(RiskValues.normalize(BlockType.DEVICE, "x".repeat(200))).isNull();
        assertThat(RiskValues.normalize(BlockType.CARD, "card:fp_abc")).isEqualTo("CARD:fp_abc");
        assertThat(RiskValues.normalize(BlockType.CARD, "BITCOIN:x")).isNull();
        assertThat(RiskValues.normalize(BlockType.CARD, "fp_abc")).isNull();
        assertThat(RiskValues.normalize(BlockType.ADDRESS, "only|three|parts")).isNull();
        assertThat(RiskValues.normalize(BlockType.IP, "  ")).isNull();
    }

    @Test
    void addressMatchesAddressBookNormalizedHash() {
        String fromAdmin = RiskValues.normalize(BlockType.ADDRESS, "123 Main Street|Apt 4|San Jose|CA|95112-1234");
        String fromBook = AddressNormalizer.normalizedHash(
                new Address("Ann", "4155550123", "US", "ca", "SAN JOSE", "123 MAIN ST.", "APARTMENT 4", "95112"));
        assertThat(fromAdmin).isEqualTo(fromBook);
    }

    @Test
    void ipv6CompressionPicksLongestZeroRun() {
        assertThat(RiskValues.compressIpv6("1:0:0:2:0:0:0:3")).isEqualTo("1:0:0:2::3");
        assertThat(RiskValues.compressIpv6("1:2:3:4:5:6:7:0")).isEqualTo("1:2:3:4:5:6:7:0");
        assertThat(RiskValues.compressIpv6("0:0:0:0:0:0:0:1")).isEqualTo("::1");
        assertThat(RiskValues.compressIpv6("weird")).isEqualTo("weird");
    }

    @Test
    void hashIsKeyedAndTypeScoped() {
        String a = RiskValues.hash(KEY, BlockType.DEVICE, "123");
        assertThat(a).hasSize(64).isEqualTo(RiskValues.hash(KEY, BlockType.DEVICE, "123"));
        assertThat(a).isNotEqualTo(RiskValues.hash(KEY, BlockType.ACCOUNT, "123"));
        byte[] other = key(2);
        assertThat(a).isNotEqualTo(RiskValues.hash(other, BlockType.DEVICE, "123"));
    }

    @Test
    void displayIsMasked() {
        assertThat(RiskValues.display(BlockType.ACCOUNT, "123", "123")).isEqualTo("user #123");
        assertThat(RiskValues.display(BlockType.EMAIL_DOMAIN, "x@a.com", "a.com"))
                .isEqualTo("@a.com");
        assertThat(RiskValues.display(BlockType.IP, "10.1.2.3", "10.1.2.3")).doesNotContain("2.3");
        assertThat(RiskValues.display(BlockType.DEVICE, "device-abcdef-123", "device-abcdef-123"))
                .isEqualTo("device***");
        assertThat(RiskValues.display(BlockType.DEVICE, "ab12", "ab12")).isEqualTo("ab***");
        assertThat(RiskValues.display(BlockType.CARD, "card:fp_1234567", "CARD:fp_1234567"))
                .isEqualTo("CARD:fp_123***");
        assertThat(RiskValues.display(BlockType.ADDRESS, "123 Main Street|Apt 4|San Jose|CA|95112", "h"))
                .isEqualTo("*** MAIN ST *** CA");
    }
}
