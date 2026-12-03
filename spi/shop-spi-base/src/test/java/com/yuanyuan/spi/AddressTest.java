package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AddressTest {

    @Test
    void toStringHidesStreetCityAndPostalCode() {
        Address a = new Address("1 Main St", "Apt 2", "Denver", "CO", "80202", "US");
        assertThat(a.toString())
                .isEqualTo("Address[state=CO, country=US]")
                .doesNotContain("Main")
                .doesNotContain("Denver")
                .doesNotContain("80202");
    }

    @Test
    void sixArgConstructorLeavesChinaFieldsEmptyAndToStringHidesThem() {
        assertThat(new Address("1 Main St", null, "Denver", "CO", "80202", "US").district())
                .isNull();
        assertThat(new Address("1 Main St", null, "Denver", "CO", "80202", "US").regionCode())
                .isNull();
        Address cn = new Address("文三路 1 号", null, "杭州市", "浙江省", "310000", "CN", "西湖区", "330106");
        assertThat(cn.toString())
                .isEqualTo("Address[state=浙江省, country=CN]")
                .doesNotContain("西湖区")
                .doesNotContain("330106")
                .doesNotContain("文三路");
    }
}
