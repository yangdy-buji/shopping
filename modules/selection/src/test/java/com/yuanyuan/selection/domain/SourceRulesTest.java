package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.ComplianceClass;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class SourceRulesTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 19);

    @Test
    void schedulingFollowsComplianceAndContract() {
        assertThat(SourceRules.skipReason(false, ComplianceClass.OFFICIAL_API, null, TODAY))
                .contains("DISABLED");
        assertThat(SourceRules.skipReason(true, ComplianceClass.OFFICIAL_API, null, TODAY))
                .isEmpty();
        assertThat(SourceRules.skipReason(true, ComplianceClass.OPERATOR_IMPORT, null, TODAY))
                .contains("NOT_SCHEDULABLE");
        assertThat(SourceRules.skipReason(true, ComplianceClass.LICENSED_VENDOR, null, TODAY))
                .contains("CONTRACT_EXPIRED");
        assertThat(SourceRules.skipReason(true, ComplianceClass.LICENSED_VENDOR, TODAY.minusDays(1), TODAY))
                .contains("CONTRACT_EXPIRED");
        assertThat(SourceRules.skipReason(true, ComplianceClass.LICENSED_VENDOR, TODAY, TODAY))
                .as("valid on the expiry day")
                .isEmpty();
    }

    @Test
    void expiringSoonIsThirtyDays() {
        assertThat(SourceRules.contractExpiringSoon(ComplianceClass.LICENSED_VENDOR, TODAY.plusDays(30), TODAY))
                .isTrue();
        assertThat(SourceRules.contractExpiringSoon(ComplianceClass.LICENSED_VENDOR, TODAY.plusDays(31), TODAY))
                .isFalse();
        assertThat(SourceRules.contractExpiringSoon(ComplianceClass.OFFICIAL_API, TODAY, TODAY))
                .isFalse();
    }

    @Test
    void errorKinds() {
        assertThat(SourceRules.errorKind(SpiException.retryable("x"))).isEqualTo("RETRYABLE");
        assertThat(SourceRules.errorKind(new IllegalStateException("x"))).isEqualTo("FAILED");
        assertThat(SourceRules.errorDetail(new IllegalStateException("y".repeat(400))))
                .hasSize(255);
    }
}
