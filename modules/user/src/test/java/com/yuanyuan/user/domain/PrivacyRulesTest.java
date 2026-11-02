package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.ConsentStatus;
import com.yuanyuan.user.api.PrivacyRequestType;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class PrivacyRulesTest {

    @Test
    void stricterPrefersDenialOrWithdrawal() {
        assertThat(PrivacyRules.stricter(ConsentStatus.GRANTED, ConsentStatus.DENIED))
                .isEqualTo(ConsentStatus.DENIED);
        assertThat(PrivacyRules.stricter(ConsentStatus.WITHDRAWN, ConsentStatus.GRANTED))
                .isEqualTo(ConsentStatus.WITHDRAWN);
        assertThat(PrivacyRules.stricter(ConsentStatus.GRANTED, ConsentStatus.GRANTED))
                .isEqualTo(ConsentStatus.GRANTED);
        assertThat(PrivacyRules.stricter(null, ConsentStatus.GRANTED)).isEqualTo(ConsentStatus.GRANTED);
        assertThat(PrivacyRules.stricter(ConsentStatus.DENIED, null)).isEqualTo(ConsentStatus.DENIED);
    }

    @Test
    void validatesVisitorIdTextVersionAndJurisdiction() {
        assertThat(PrivacyRules.validVisitorId("v-1f0c2a9e-0d4b")).isTrue();
        assertThat(PrivacyRules.validVisitorId("short")).isFalse();
        assertThat(PrivacyRules.validVisitorId("a@b.example")).isFalse();
        assertThat(PrivacyRules.validVisitorId(null)).isFalse();
        assertThat(PrivacyRules.validTextVersion("cookie-v1")).isTrue();
        assertThat(PrivacyRules.validTextVersion("has space")).isFalse();
        assertThat(PrivacyRules.validTextVersion(null)).isFalse();
        assertThat(PrivacyRules.jurisdiction(" ca ")).isEqualTo("CA");
        assertThat(PrivacyRules.jurisdiction("ZZ")).isNull();
        assertThat(PrivacyRules.jurisdiction("")).isNull();
        assertThat(PrivacyRules.jurisdiction(null)).isNull();
    }

    @Test
    void onlyOptOutIsAllowedWithoutSignIn() {
        assertThat(PrivacyRules.requiresSignIn(PrivacyRequestType.OPT_OUT_SALE)).isFalse();
        for (PrivacyRequestType t : new PrivacyRequestType[] {
            PrivacyRequestType.ACCESS, PrivacyRequestType.DELETE, PrivacyRequestType.CORRECT, PrivacyRequestType.EXPORT
        }) {
            assertThat(PrivacyRules.requiresSignIn(t)).isTrue();
            assertThat(PrivacyRules.phrase(t)).isNotBlank();
        }
        assertThat(PrivacyRules.phrase(PrivacyRequestType.OPT_OUT_SALE)).contains("opt out");
    }

    @Test
    void dueDateIs45DaysInBusinessZone() {
        Instant received = Instant.parse("2026-12-22T07:30:00Z");
        Instant due = PrivacyRules.dueAt(received);
        assertThat(due).isEqualTo(Instant.parse("2027-02-05T07:30:00Z"));
        // 洛杉矶时间 2027-02-04 23:30
        assertThat(PrivacyRules.formatDueDate(due)).isEqualTo("February 4, 2027");
        assertThat(PrivacyRules.truncate("abcdef", 3)).isEqualTo("abc");
        assertThat(PrivacyRules.truncate(null, 3)).isNull();
        assertThat(PrivacyRules.truncate("ab", 3)).isEqualTo("ab");
    }
}
