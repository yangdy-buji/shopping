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
}
