package com.yuanyuan.product.domain.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ListingError;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SkillReleaseRulesTest {

    record R(String version, String status) {}

    static Optional<R> resolve(String alias, R... rows) {
        return SkillReleaseRules.resolve(alias, List.of(rows), R::version, R::status);
    }

    @Test
    void reviewerMustDifferFromPublisher() {
        SkillReleaseRules.requireReviewer(1L, 2L);
        assertThatThrownBy(() -> SkillReleaseRules.requireReviewer(2L, 2L))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ListingError.LISTING_SKILL_REVIEW_REQUIRED));
        assertThatThrownBy(() -> SkillReleaseRules.requireReviewer(null, 2L)).isInstanceOf(BizException.class);
    }

    @Test
    void versionsCompareNumerically() {
        assertThat(SkillReleaseRules.compare("1.10.0", "1.9.9")).isPositive();
        assertThat(SkillReleaseRules.compare("2.0.0", "1.99.0")).isPositive();
        assertThat(SkillReleaseRules.compare("1.5.0", "1.5.0")).isZero();
        assertThat(SkillReleaseRules.major("2.1.0")).isEqualTo(2);
        assertThat(SkillReleaseRules.isFixedVersion("1.5.0")).isTrue();
        assertThat(SkillReleaseRules.isFixedVersion("v1")).isFalse();
        assertThatThrownBy(() -> SkillReleaseRules.major("v1")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aliasesPointToNewestPublishedAndHideUnpublished() {
        R[] rows = {
            new R("1.9.0", "PUBLISHED"),
            new R("1.10.0", "PUBLISHED"),
            new R("1.11.0", "STAGED"),
            new R("1.12.0", "DEPRECATED"),
            new R("1.13.0", "REJECTED"),
            new R("2.0.0", "PUBLISHED")
        };
        assertThat(resolve("v1", rows)).contains(rows[1]);
        assertThat(resolve("v2", rows)).contains(rows[5]);
        assertThat(resolve("latest", rows)).contains(rows[5]);
        assertThat(resolve("v3", rows)).isEmpty();
        assertThat(resolve("1.9.0", rows)).contains(rows[0]);
        assertThat(resolve("1.12.0", rows)).as("废弃版本的固定目录仍可下载").contains(rows[3]);
        assertThat(resolve("1.11.0", rows)).as("未发布不可见").isEmpty();
        assertThat(resolve("1.13.0", rows)).isEmpty();
        assertThat(resolve("nonsense", rows)).isEmpty();
        assertThat(resolve(null, rows)).isEmpty();
    }

    @Test
    void majorAliasKeepsWorkingWhenWholeMajorIsDeprecated() {
        R old = new R("1.2.0", "DEPRECATED");
        R older = new R("1.1.0", "DEPRECATED");
        R next = new R("2.0.0", "PUBLISHED");
        assertThat(resolve("v1", old, older, next)).contains(old);
        assertThat(resolve("latest", old, older, next)).contains(next);
    }

    @Test
    void changelogSectionStopsAtNextHeading() {
        String md = "# Changelog\n\n## 1.5.0 — 2026-11-04\n- a\n- b\n\n## 1.4.0 — 2026-11-04\n- c\n\n## 1.0.0\n- d\n";
        assertThat(SkillReleaseRules.changelogSection(md, "1.5.0")).isEqualTo("- a\n- b");
        assertThat(SkillReleaseRules.changelogSection(md, "1.0.0")).isEqualTo("- d");
        assertThat(SkillReleaseRules.changelogSection(md, "1.4")).isEmpty();
        assertThat(SkillReleaseRules.changelogSection(null, "1.5.0")).isEmpty();
    }
}
