package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.PrivacyRequestType;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 一期收尾 A1 / A7 的纯规则（变更 iteration-4 #305、#307、#320–#322）。 */
class PhaseOneUserRulesTest {

    static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");

    @Test
    void disposableDomainsMatchSubdomainsButNotLookalikes() {
        Set<String> list = Set.of("mailinator.com", "yopmail.com");
        assertThat(RiskSignalRules.disposable("a@mailinator.com", list)).isTrue();
        assertThat(RiskSignalRules.disposable("a@X.Mailinator.COM", list)).isTrue();
        assertThat(RiskSignalRules.disposable("a@notmailinator.com", list)).isFalse();
        assertThat(RiskSignalRules.disposable("a@gmail.com", list)).isFalse();
        assertThat(RiskSignalRules.disposable("broken", list)).isFalse();
        assertThat(RiskSignalRules.disposable(null, list)).isFalse();
    }

    @Test
    void newAccountAndThresholds() {
        assertThat(RiskSignalRules.newAccount(NOW.minus(Duration.ofHours(2)), NOW, Duration.ofHours(24)))
                .isTrue();
        assertThat(RiskSignalRules.newAccount(NOW.minus(Duration.ofDays(2)), NOW, Duration.ofHours(24)))
                .isFalse();
        assertThat(RiskSignalRules.newAccount(null, NOW, Duration.ofHours(24))).isFalse();
        assertThat(RiskSignalRules.reached(5, 5)).isTrue();
        assertThat(RiskSignalRules.reached(4, 5)).isFalse();
        assertThat(RiskSignalRules.reached(100, 0)).as("阈值 0 = 关闭").isFalse();
    }

    @Test
    void privacyTaskActionsDueAndExport() {
        assertThat(PrivacyRules.taskAction(PrivacyRequestType.ACCESS)).isEqualTo("EXPORT");
        assertThat(PrivacyRules.taskAction(PrivacyRequestType.EXPORT)).isEqualTo("EXPORT");
        assertThat(PrivacyRules.taskAction(PrivacyRequestType.DELETE)).isEqualTo("DELETE");
        assertThat(PrivacyRules.taskAction(PrivacyRequestType.CORRECT)).isEqualTo("CORRECT");
        assertThat(PrivacyRules.taskAction(PrivacyRequestType.OPT_OUT_SALE)).isNull();

        Instant due = NOW.plus(Duration.ofDays(3));
        assertThat(PrivacyRules.effectiveDue(due, null)).isEqualTo(due);
        assertThat(PrivacyRules.effectiveDue(due, due.plus(Duration.ofDays(10))))
                .isEqualTo(due.plus(Duration.ofDays(10)));
        assertThat(PrivacyRules.daysLeft(due, NOW)).isEqualTo(3);
        assertThat(PrivacyRules.daysLeft(NOW.minus(Duration.ofHours(1)), NOW)).isEqualTo(-1);

        assertThat(PrivacyRules.validExtension(45)).isTrue();
        assertThat(PrivacyRules.validExtension(46)).isFalse();
        assertThat(PrivacyRules.validExtension(0)).isFalse();

        Instant done = NOW.minus(Duration.ofDays(29));
        assertThat(PrivacyRules.exportAvailable(PrivacyRequestType.EXPORT, "COMPLETED", done, NOW))
                .isTrue();
        assertThat(PrivacyRules.exportAvailable(
                        PrivacyRequestType.EXPORT, "COMPLETED", NOW.minus(Duration.ofDays(31)), NOW))
                .isFalse();
        assertThat(PrivacyRules.exportAvailable(PrivacyRequestType.DELETE, "COMPLETED", done, NOW))
                .isFalse();
        assertThat(PrivacyRules.exportAvailable(PrivacyRequestType.ACCESS, "IN_PROGRESS", done, NOW))
                .isFalse();
    }
}
