package com.yuanyuan.cs.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.NoticeStage;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.Ruling;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 投诉与举报规则（迭代 5 切片 5D）：动作判定与执行共用、阶段迁移、DMCA 要素、等待期与恢复阻断。 */
class ComplaintAndNoticeRulesTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");

    static NoticeRules.Facts facts(String kind, NoticeStage stage, boolean reviewed, Instant due, boolean action) {
        return new NoticeRules.Facts(kind, stage, true, reviewed, due, action);
    }

    // ---------------------------------------------------------------- 投诉

    @Test
    void complaintPriorityAndRuleAction() {
        assertThat(ComplaintRules.priority("SAFETY")).isEqualTo(Priority.P1);
        assertThat(ComplaintRules.priority("COUNTERFEIT")).isEqualTo(Priority.P2);
        assertThat(ComplaintRules.priority("QUALITY")).isEqualTo(Priority.P3);
        assertThat(ComplaintRules.actions(CaseStatus.NEW, false)).containsExactly("RULE");
        assertThat(ComplaintRules.actions(CaseStatus.ASSIGNED, true)).isEmpty();
        assertThat(ComplaintRules.actions(CaseStatus.WAIT_REQUESTER, false)).isEmpty();
        assertThat(ComplaintRules.actions(CaseStatus.RESOLVED, false)).isEmpty();
        assertThatThrownBy(() -> ComplaintRules.requireRule(CaseStatus.CLOSED, false))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_CASE_STATE");
    }

    @Test
    void rejectCarriesNoDispositionAndResolutionFollowsDispositions() {
        assertThat(ComplaintRules.invalidDispositions(Ruling.REJECT, 1, false, false))
                .isEqualTo("cs.rejectHasNoDisposition");
        assertThat(ComplaintRules.invalidDispositions(Ruling.REJECT, 0, true, false))
                .isEqualTo("cs.rejectHasNoDisposition");
        assertThat(ComplaintRules.invalidDispositions(Ruling.REJECT, 0, false, false))
                .isNull();
        assertThat(ComplaintRules.invalidDispositions(Ruling.SUPPORT_COMPLAINANT, 21, false, false))
                .isEqualTo("cs.tooManyOffers");
        assertThat(ComplaintRules.resolution(Ruling.SUPPORT_COMPLAINANT, true, true))
                .isEqualTo(ResolutionCode.COMPENSATED);
        assertThat(ComplaintRules.resolution(Ruling.SUPPORT_COMPLAINANT, false, true))
                .isEqualTo(ResolutionCode.TAKEN_DOWN);
        assertThat(ComplaintRules.resolution(Ruling.SUPPORT_COMPLAINANT, false, false))
                .isEqualTo(ResolutionCode.ANSWERED);
        assertThat(ComplaintRules.resolution(Ruling.REJECT, false, false)).isEqualTo(ResolutionCode.REJECTED);
    }

    // ---------------------------------------------------------------- 通知动作

    @Test
    void noticeActionsFollowStage() {
        assertThat(NoticeRules.actions(
                        CaseStatus.NEW, facts("COPYRIGHT", NoticeStage.RECEIVED, false, null, false), NOW))
                .containsExactly("REVIEW_NOTICE");
        assertThat(NoticeRules.actions(
                        CaseStatus.NEW, facts("COPYRIGHT", NoticeStage.RECEIVED, true, null, false), NOW))
                .containsExactly("TAKEDOWN");
        assertThat(NoticeRules.actions(
                        CaseStatus.ASSIGNED, facts("COPYRIGHT", NoticeStage.SELLER_NOTIFIED, true, null, false), NOW))
                .containsExactly("COUNTER_NOTICE", "UPHOLD", "RIGHTS_HOLDER_ACTION");
        // 商标没有法定反通知等待期：下架后法务可直接恢复或维持
        assertThat(NoticeRules.actions(
                        CaseStatus.ASSIGNED, facts("TRADEMARK", NoticeStage.SELLER_NOTIFIED, true, null, false), NOW))
                .containsExactly("RESTORE", "UPHOLD", "RIGHTS_HOLDER_ACTION");
        assertThat(NoticeRules.actions(
                        CaseStatus.ASSIGNED,
                        facts("PROHIBITED_ITEM", NoticeStage.SELLER_NOTIFIED, true, null, false),
                        NOW))
                .containsExactly("RESTORE", "UPHOLD");
        assertThat(NoticeRules.actions(
                        CaseStatus.RESOLVED, facts("COPYRIGHT", NoticeStage.RECEIVED, false, null, false), NOW))
                .isEmpty();
    }

    @Test
    void copyrightRestoreWaitsForThePeriodAndCourtAction() {
        Instant due = NOW.plusSeconds(3600);
        NoticeRules.Facts waiting = facts("COPYRIGHT", NoticeStage.WAITING_PERIOD, true, due, false);
        assertThat(NoticeRules.restoreBlocker(waiting, NOW)).contains(CsError.CS_RESTORE_NOT_DUE);
        assertThat(NoticeRules.actions(CaseStatus.ASSIGNED, waiting, NOW)).doesNotContain("RESTORE");
        assertThatThrownBy(() -> NoticeRules.require("RESTORE", CaseStatus.ASSIGNED, waiting, NOW))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_RESTORE_NOT_DUE");
        assertThat(NoticeRules.actions(CaseStatus.ASSIGNED, waiting, due)).contains("RESTORE", "UPHOLD");

        NoticeRules.Facts sued = facts("COPYRIGHT", NoticeStage.WAITING_PERIOD, true, due, true);
        assertThatThrownBy(() -> NoticeRules.require("RESTORE", CaseStatus.ASSIGNED, sued, due.plusSeconds(1)))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_RESTORE_BLOCKED");
        assertThat(NoticeRules.actions(CaseStatus.ASSIGNED, sued, due)).containsExactly("UPHOLD");
        // 版权在反通知之前不能恢复（没有等待期结论）
        assertThat(NoticeRules.restoreBlocker(facts("COPYRIGHT", NoticeStage.SELLER_NOTIFIED, true, null, false), NOW))
                .contains(CsError.CS_CASE_STATE);
    }

    @Test
    void takenDownNoticesCannotBeClosedGenerically() {
        NoticeRules.Facts down = facts("COPYRIGHT", NoticeStage.SELLER_NOTIFIED, true, null, false);
        assertThat(NoticeRules.blocksGenericClose(down)).isTrue();
        assertThat(NoticeRules.merge(List.of("NOTE", "RESOLVE", "CLOSE"), CaseStatus.ASSIGNED, down, NOW))
                .doesNotContain("RESOLVE", "CLOSE")
                .contains("NOTE", "UPHOLD");
        assertThat(NoticeRules.blocksGenericClose(facts("COPYRIGHT", NoticeStage.RECEIVED, false, null, false)))
                .isFalse();
        assertThat(NoticeRules.blocksGenericClose(null)).isFalse();
        assertThat(NoticeRules.merge(List.of("WAIT_REQUESTER", "NOTE"), CaseStatus.ASSIGNED, down, NOW))
                .doesNotContain("WAIT_REQUESTER");
        assertThat(NoticeRules.requesterActions(List.of("REPLY", "WITHDRAW"), down))
                .containsExactly("REPLY");
        assertThat(NoticeRules.requesterActions(List.of("REPLY", "WITHDRAW"), null))
                .contains("WITHDRAW");
    }

    @Test
    void stageTransitions() {
        assertThat(NoticeRules.canMove(NoticeStage.RECEIVED, NoticeStage.TAKEN_DOWN))
                .isTrue();
        assertThat(NoticeRules.canMove(NoticeStage.RECEIVED, NoticeStage.RESTORED))
                .isFalse();
        assertThat(NoticeRules.canMove(NoticeStage.WAITING_PERIOD, NoticeStage.RESTORED))
                .isTrue();
        assertThat(NoticeRules.canMove(NoticeStage.UPHELD, NoticeStage.RESTORED))
                .isFalse();
        assertThatThrownBy(() -> NoticeRules.requireMove(NoticeStage.REJECTED, NoticeStage.TAKEN_DOWN))
                .isInstanceOf(BizException.class);
    }

    // ---------------------------------------------------------------- 要素与等待期

    @Test
    void dmcaNoticeRequiresEveryElement() {
        NoticeRules.Submission empty =
                new NoticeRules.Submission("COPYRIGHT", 0, 0, null, null, null, null, null, null, false, false, null);
        assertThat(NoticeRules.missing(empty, false))
                .containsExactly(
                        "workDescription",
                        "infringingUrls",
                        "name",
                        "email",
                        "phone",
                        "address",
                        "goodFaithStatement",
                        "accuracyStatement",
                        "signature");
        NoticeRules.Submission full = new NoticeRules.Submission(
                "TRADEMARK", 0, 1, null, "Reg. 123", "Ann", "a@x.com", "+1 555", "1 Main St", true, true, "Ann");
        assertThat(NoticeRules.missing(full, false)).isEmpty();
        NoticeRules.Submission report = new NoticeRules.Submission(
                "PROHIBITED_ITEM", 1, 0, "unsafe", null, null, null, null, null, false, false, null);
        assertThat(NoticeRules.missing(report, false)).containsExactly("email");
        assertThat(NoticeRules.missing(report, true)).isEmpty();
        assertThat(NoticeRules.missingCounter("s", "url", "n", "e@x.com", "p", "a", false, " "))
                .containsExactly("consentToJurisdiction", "signature");
    }

    @Test
    void waitingPeriodCountsBusinessDays() {
        // 2026-12-10 是周四：10 个工作日后为 12-24（周四），跨两个周末
        Instant thu = Instant.parse("2026-12-10T18:00:00Z");
        assertThat(NoticeRules.plusBusinessDays(thu, 10)).isEqualTo(Instant.parse("2026-12-24T18:00:00Z"));
        // 周五收到：1 个工作日后为下周一
        Instant fri = Instant.parse("2026-12-11T18:00:00Z");
        assertThat(NoticeRules.plusBusinessDays(fri, 1)).isEqualTo(Instant.parse("2026-12-14T18:00:00Z"));
        assertThat(NoticeRules.clampWaitDays(3)).isEqualTo(10);
        assertThat(NoticeRules.clampWaitDays(12)).isEqualTo(12);
        assertThat(NoticeRules.clampWaitDays(30)).isEqualTo(14);
    }
}
