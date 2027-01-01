package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.BuyerApi.Address;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 中国地址格式与标准化哈希（中国站设计 §5.5，变更 cn-#24）；美国地址哈希口径不变。 */
class ChinaAddressRulesTest {

    @Test
    void phonesAreNormalizedAndCheckedAsMainlandMobiles() {
        assertThat(ChinaAddressRules.normalizePhone("+86 138-0013-8000")).isEqualTo("13800138000");
        assertThat(ChinaAddressRules.normalizePhone("0086 13800138000")).isEqualTo("13800138000");
        assertThat(ChinaAddressRules.normalizePhone("8613800138000")).isEqualTo("13800138000");
        assertThat(ChinaAddressRules.normalizePhone(null)).isNull();
        assertThat(ChinaAddressRules.validMobile("13800138000")).isTrue();
        assertThat(ChinaAddressRules.validMobile("12800138000")).isFalse();
        assertThat(ChinaAddressRules.validMobile("1380013800")).isFalse();
        assertThat(ChinaAddressRules.validMobile("+14155550101")).isFalse();
    }

    @Test
    void postalCodeIsOptionalAndRegionCodeIsSixDigits() {
        assertThat(ChinaAddressRules.validPostalCode(null)).isTrue();
        assertThat(ChinaAddressRules.validPostalCode(" ")).isTrue();
        assertThat(ChinaAddressRules.validPostalCode("310000")).isTrue();
        assertThat(ChinaAddressRules.validPostalCode("94107")).isFalse();
        assertThat(ChinaAddressRules.validRegionCode("330106")).isTrue();
        assertThat(ChinaAddressRules.validRegionCode("33010")).isFalse();
        assertThat(ChinaAddressRules.validRegionCode(null)).isFalse();
    }

    @Test
    void locationIsOptionalPairedAndInsideChina() {
        BigDecimal lng = new BigDecimal("119.978");
        BigDecimal lat = new BigDecimal("30.247");
        assertThat(ChinaAddressRules.validLocation(null, null)).isTrue();
        assertThat(ChinaAddressRules.validLocation(lng, lat)).isTrue();
        assertThat(ChinaAddressRules.validLocation(lat, lng)).isFalse();
        assertThat(ChinaAddressRules.validLocation(lng, null)).isFalse();
        assertThat(ChinaAddressRules.validLocation(null, lat)).isFalse();
    }

    @Test
    void usHashKeyIsUnchanged() {
        Address us = new Address(
                "Ann", "+14155550101", "US", "CA", "San Francisco", "417 Montgomery Street", "Suite 5", "94104-1234");
        assertThat(AddressNormalizer.normalizedHash(us))
                .isEqualTo(Hashes.sha256Hex("417 MONTGOMERY ST|STE 5|SAN FRANCISCO|CA|94104|US"));
    }

    @Test
    void chinaHashKeepsChineseTextAndKeysOnRegionCode() {
        Address a = cn("330106", "文三路 478 号", "华星时代广场 A 座");
        Address samePlaceOtherSpacing = cn("330106", "文三路478号", "华星时代广场A座");
        Address otherDistrict = cn("330105", "文三路 478 号", "华星时代广场 A 座");
        Address otherStreet = cn("330106", "文二路 478 号", "华星时代广场 A 座");
        assertThat(AddressNormalizer.normalizedHash(a))
                .isEqualTo(AddressNormalizer.normalizedHash(samePlaceOtherSpacing))
                .isNotEqualTo(AddressNormalizer.normalizedHash(otherDistrict))
                .isNotEqualTo(AddressNormalizer.normalizedHash(otherStreet));
    }

    static Address cn(String regionCode, String line1, String line2) {
        return new Address("张三", "13800138000", "CN", "浙江省", "杭州市", line1, line2, null, "西湖区", regionCode);
    }
}
