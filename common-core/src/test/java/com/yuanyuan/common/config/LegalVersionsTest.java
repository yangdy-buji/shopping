package com.yuanyuan.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LegalVersionsTest {

    private static SysConfig config(Map<String, String> values) {
        return key -> Optional.ofNullable(values.get(key));
    }

    @Test
    void readsConfiguredVersionTrimmed() {
        assertThat(LegalVersions.termsVersion(config(Map.of(LegalVersions.TERMS_VERSION_KEY, " 2027-01-15 "))))
                .isEqualTo("2027-01-15");
    }

    @Test
    void fallsBackToDefaultWhenMissingOrInvalid() {
        assertThat(LegalVersions.termsVersion(config(Map.of()))).isEqualTo(LegalVersions.DEFAULT_TERMS_VERSION);
        assertThat(LegalVersions.termsVersion(config(Map.of(LegalVersions.TERMS_VERSION_KEY, ""))))
                .isEqualTo("2026-11-02");
        assertThat(LegalVersions.termsVersion(config(Map.of(LegalVersions.TERMS_VERSION_KEY, "v1; DROP"))))
                .isEqualTo("2026-11-02");
        assertThat(LegalVersions.termsVersion(config(Map.of(LegalVersions.TERMS_VERSION_KEY, "x".repeat(33)))))
                .isEqualTo("2026-11-02");
    }
}
