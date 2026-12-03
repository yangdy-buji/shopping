package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PhoneNumbersTest {

    @Test
    void chinaSiteAcceptsMainlandMobilesOnly() {
        assertThat(PhoneNumbers.normalize("13800138000", true)).isEqualTo("+8613800138000");
        assertThat(PhoneNumbers.normalize(" +86 138-0013-8000 ", true)).isEqualTo("+8613800138000");
        assertThat(PhoneNumbers.normalize("86 13800138000", true)).isEqualTo("+8613800138000");
        assertThat(PhoneNumbers.normalize("008613800138000", true)).isEqualTo("+8613800138000");
        assertThat(PhoneNumbers.normalize("12800138000", true)).isNull();
        assertThat(PhoneNumbers.normalize("+14155550100", true)).isNull();
        assertThat(PhoneNumbers.normalize("1380013800a", true)).isNull();
        assertThat(PhoneNumbers.normalize("", true)).isNull();
        assertThat(PhoneNumbers.normalize(null, true)).isNull();
    }

    @Test
    void otherSitesNeedE164() {
        assertThat(PhoneNumbers.normalize("+1 (415) 555-0100", false)).isEqualTo("+14155550100");
        assertThat(PhoneNumbers.normalize("4155550100", false)).isNull();
        assertThat(PhoneNumbers.normalize("+0123456789", false)).isNull();
    }

    @Test
    void masks() {
        assertThat(PhoneNumbers.mask("+8613800138000")).isEqualTo("138****8000");
        assertThat(PhoneNumbers.mask("+14155550100")).isEqualTo("***0100");
        assertThat(PhoneNumbers.mask(null)).isEqualTo("***");
    }
}
