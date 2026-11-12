package com.yuanyuan.web.admin.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.report.api.ConsistencyReviewApi;
import com.yuanyuan.report.api.ReportError;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** 巡检差异复核接口（变更 iteration-5 #721）：权限声明、理由透传、逐条审计与复核同一事务、不支持的组合原样抛出。 */
class ConsistencyRecheckAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-11-12T00:00:00Z");

    final ConsistencyReviewApi review = mock(ConsistencyReviewApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final PlatformTransactionManager txm = mock(PlatformTransactionManager.class);
    final ConsistencyRecheckAdminController controller =
            new ConsistencyRecheckAdminController(review, audit, new TransactionTemplate(txm));

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.setRemoteAddr("10.0.0.9");
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.ADMIN, 9L, 1L, "fin", Set.of("payment:reconcile"), NOW, NOW, 1L));
        return http;
    }

    @Test
    void requiresTheReconcilePermission() {
        RequirePermission p = ConsistencyRecheckAdminController.class.getAnnotation(RequirePermission.class);
        assertThat(p.value()).containsExactly(Permissions.PAYMENT_RECONCILE);
    }

    @Test
    void resolvedDiffsAreAuditedOneByOneInTheSameTransaction() {
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(review.recheck(any()))
                .thenReturn(new ConsistencyReviewApi.RecheckResult(
                        4,
                        3,
                        List.of(
                                new ConsistencyReviewApi.ResolvedDiff(11, 4, "S1", LocalDate.of(2026, 11, 4)),
                                new ConsistencyReviewApi.ResolvedDiff(12, 4, "S2", LocalDate.of(2026, 11, 5))),
                        1,
                        0));

        var r = controller.recheck(
                4, new ConsistencyRecheckAdminController.ReportRecheckRequest("  rule fix  "), admin());

        assertThat(r.resolved()).isEqualTo(2);
        assertThat(r.checked()).isEqualTo(3);
        assertThat(r.stillOpen()).isEqualTo(1);
        assertThat(r.resolvedDiffs())
                .extracting(ConsistencyRecheckAdminController.ReportRecheckedDiff::id)
                .containsExactly("11", "12");
        ArgumentCaptor<ConsistencyReviewApi.RecheckCommand> cmd =
                ArgumentCaptor.forClass(ConsistencyReviewApi.RecheckCommand.class);
        verify(review).recheck(cmd.capture());
        assertThat(cmd.getValue()).isEqualTo(new ConsistencyReviewApi.RecheckCommand(4, "rule fix"));
        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit, times(2)).record(a.capture());
        assertThat(a.getAllValues()).allSatisfy(x -> {
            assertThat(x.action()).isEqualTo("report:consistency:recheck");
            assertThat(x.targetType()).isEqualTo("CONSISTENCY_DIFF");
            assertThat(x.accountId()).isEqualTo(9L);
            assertThat(x.reason()).isEqualTo("rule fix");
            assertThat(x.ip()).isEqualTo("10.0.0.9");
        });
        assertThat(a.getAllValues().get(0).detail())
                .containsEntry("orderNo", "S1")
                .containsEntry("to", "RESOLVED");
        verify(txm).commit(any());
    }

    @Test
    void missingReasonAndUnsupportedChecksSurfaceTheModuleErrors() {
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(review.recheck(new ConsistencyReviewApi.RecheckCommand(4, null)))
                .thenThrow(new BizException(com.yuanyuan.common.CommonError.COMMON_INVALID_ARGUMENT));
        when(review.recheck(new ConsistencyReviewApi.RecheckCommand(11, "x")))
                .thenThrow(new BizException(ReportError.REPORT_RECHECK_UNSUPPORTED));

        assertThatThrownBy(() -> controller.recheck(4, null, admin())).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.recheck(
                        4, new ConsistencyRecheckAdminController.ReportRecheckRequest(null), admin()))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.recheck(
                        11, new ConsistencyRecheckAdminController.ReportRecheckRequest("x"), admin()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ReportError.REPORT_RECHECK_UNSUPPORTED);
        verify(audit, never()).record(any());
        verify(txm, never()).commit(any());
    }
}
