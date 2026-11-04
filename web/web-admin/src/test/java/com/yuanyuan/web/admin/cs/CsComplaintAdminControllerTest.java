package com.yuanyuan.web.admin.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CounterNoticeInput;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.api.Ruling;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCounterNoticeRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsMoney;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsNoticeDecisionRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsNoticeReviewRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsReasonRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsRuleCompensation;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsRuleRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsTakedownRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 投诉与举报后台接口（迭代 5 切片 5D）：入参转换、侵权通知权限、审计。 */
class CsComplaintAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");

    final OpsCaseApi cases = mock(OpsCaseApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final CsComplaintAdminController controller = new CsComplaintAdminController(
            cases, audit, new TransactionTemplate(mock(PlatformTransactionManager.class)));

    static MockHttpServletRequest as(String... permissions) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.ADMIN, 7L, 1L, "ops", Set.of(permissions), NOW, NOW, 1L));
        return http;
    }

    void caseType(CaseType type) {
        CaseSummaryView s = new CaseSummaryView(
                "CS1", type, "", "s", CaseStatus.NEW, Priority.P2, CaseChannel.WEB, null, null, null, null, null, NOW);
        when(cases.detail("CS1"))
                .thenReturn(new CaseDetailView(
                        s,
                        RequesterType.GUEST,
                        0,
                        0,
                        null,
                        null,
                        null,
                        false,
                        List.of(),
                        null,
                        null,
                        List.of(),
                        List.of(),
                        List.of()));
    }

    @Test
    void ruleConvertsCompensationAndTakedownsAndIsAudited() {
        controller.rule(
                "CS1",
                new CsRuleRequest(
                        "r-1",
                        "support_complainant",
                        "Confirmed",
                        List.of("7001", " "),
                        new CsRuleCompensation(
                                "COUNTERFEIT_MULTIPLE",
                                "SELLER",
                                null,
                                new CsMoney("15.00", "USD"),
                                "2",
                                "COUPON",
                                null)),
                as(Permissions.CS_COMPLAINT, Permissions.CS_COMPENSATION));
        ArgumentCaptor<OpsCaseApi.RuleComplaintCommand> c =
                ArgumentCaptor.forClass(OpsCaseApi.RuleComplaintCommand.class);
        verify(cases).ruleComplaint(c.capture());
        OpsCaseApi.RuleComplaintCommand cmd = c.getValue();
        assertThat(cmd.ruling()).isEqualTo(Ruling.SUPPORT_COMPLAINANT);
        assertThat(cmd.takedownOfferIds()).containsExactly(7001L);
        assertThat(cmd.compensation().type()).isEqualTo(CompensationType.COUNTERFEIT_MULTIPLE);
        assertThat(cmd.compensation().bearer()).isEqualTo(CompensationBearer.SELLER);
        assertThat(cmd.compensation().sellerId()).isEqualTo(1L);
        assertThat(cmd.compensation().baseAmount()).isEqualTo(Money.usd("15.00"));
        assertThat(cmd.compensation().multiple()).isEqualByComparingTo(new BigDecimal("2"));
        assertThat(cmd.compensation().amount()).isNull();
        assertThat(cmd.compensation().payoutMethod()).isEqualTo(PayoutMethod.COUPON);
        assertThat(cmd.operatorId()).isEqualTo(7L);
        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit).record(a.capture());
        assertThat(a.getValue().action()).isEqualTo("cs:complaint:rule");
    }

    @Test
    void compensationInARulingNeedsTheCompensationPermission() {
        assertThatThrownBy(() -> controller.rule(
                        "CS1",
                        new CsRuleRequest(
                                "r-1",
                                "SUPPORT_COMPLAINANT",
                                "ok",
                                null,
                                new CsRuleCompensation(
                                        "GOODWILL", null, new CsMoney("5.00", "USD"), null, null, null, null)),
                        as(Permissions.CS_COMPLAINT, Permissions.CS_IP_NOTICE)))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("COMMON_FORBIDDEN");
        verify(cases, never()).ruleComplaint(any());
    }

    @Test
    void ruleValidatesInput() {
        MockHttpServletRequest http = as(Permissions.CS_COMPLAINT);
        assertThatThrownBy(() -> controller.rule("CS1", new CsRuleRequest(" ", "REJECT", "x", null, null), http))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.rule(
                        "CS1",
                        new CsRuleRequest(
                                "r",
                                "REJECT",
                                "x",
                                null,
                                new CsRuleCompensation(null, null, null, null, "two", null, null)),
                        http))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.rule("CS1", new CsRuleRequest("r", "MAYBE", "x", null, null), http))
                .isInstanceOf(BizException.class);
        controller.rule("CS1", new CsRuleRequest("r", "REJECT", "x", null, null), http);
        verify(cases).ruleComplaint(any());
        assertThat(CsComplaintAdminController.compensation(null, 1)).isNull();
        assertThat(CsComplaintAdminController.compensation(
                                new CsRuleCompensation(null, null, new CsMoney("5.00", null), null, null, null, "r"), 1)
                        .amount())
                .isEqualTo(Money.usd("5.00"));
    }

    @Test
    void ipNoticesNeedTheLegalPermission() {
        caseType(CaseType.IP_NOTICE);
        assertThatThrownBy(() ->
                        controller.review("CS1", new CsNoticeReviewRequest(true, null), as(Permissions.CS_COMPLAINT)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("COMMON_FORBIDDEN");
        verify(cases, never()).reviewNotice(any(), eq(true), any(), anyLong());
        controller.review("CS1", new CsNoticeReviewRequest(null, null), as(Permissions.CS_IP_NOTICE));
        verify(cases).reviewNotice("CS1", true, null, 7L);
        controller.takedown("CS1", new CsTakedownRequest(List.of("7001")), as(Permissions.CS_IP_NOTICE));
        verify(cases).takedown("CS1", List.of(7001L), 7L);
        controller.takedown("CS1", null, as(Permissions.CS_IP_NOTICE));
        verify(cases).takedown("CS1", List.of(), 7L);
        controller.decide("CS1", new CsNoticeDecisionRequest(true, "ok"), as(Permissions.CS_IP_NOTICE));
        verify(cases).restoreOrUphold("CS1", true, "ok", 7L);
    }

    @Test
    void reportsCanBeHandledWithTheComplaintPermission() {
        caseType(CaseType.REPORT);
        controller.decide("CS1", new CsNoticeDecisionRequest(null, "keep"), as(Permissions.CS_COMPLAINT));
        verify(cases).restoreOrUphold("CS1", false, "keep", 7L);
        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit).record(a.capture());
        assertThat(a.getValue().action()).isEqualTo("cs:notice:uphold");
    }

    @Test
    void counterNoticeRightsHolderActionContactAndLegalHold() {
        MockHttpServletRequest http = as(Permissions.CS_IP_NOTICE);
        controller.counter(
                "CS1", new CsCounterNoticeRequest("s", "url", "Bob", "b@x.test", "1", "addr", true, "Bob"), http);
        ArgumentCaptor<CounterNoticeInput> in = ArgumentCaptor.forClass(CounterNoticeInput.class);
        verify(cases).recordCounterNotice(eq("CS1"), in.capture(), eq(7L));
        assertThat(in.getValue().consentToJurisdiction()).isTrue();
        assertThat(in.getValue().toString()).doesNotContain("b@x.test");
        assertThat(new CsCounterNoticeRequest("s", "u", "n", "b@x.test", "1", "a", null, "s").toString())
                .doesNotContain("b@x.test");

        controller.rightsHolderAction("CS1", null, http);
        verify(cases).markRightsHolderAction("CS1", null, 7L);

        assertThatThrownBy(() -> controller.revealCounter("CS1", new CsReasonRequest(" "), http))
                .isInstanceOf(BizException.class);
        when(cases.revealCounterContact("CS1")).thenReturn(null);
        assertThatThrownBy(() -> controller.revealCounter("CS1", new CsReasonRequest("forward"), http))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("COMMON_NOT_FOUND");
        when(cases.revealCounterContact("CS1"))
                .thenReturn(new OpsCaseApi.CounterContactView("CS1", "Bob", "b@x.test", "1", "addr"));
        assertThat(controller
                        .revealCounter("CS1", new CsReasonRequest("x".repeat(300)), http)
                        .email())
                .isEqualTo("b@x.test");

        controller.releaseHold("CS1", new CsReasonRequest("done"), http);
        verify(cases).releaseLegalHold("CS1", "done", 7L);
        verify(cases, never()).takedown(any(), anyList(), anyLong());
    }
}
