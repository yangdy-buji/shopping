package com.yuanyuan.web.admin.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.settlement.api.SettlementOpsApi;
import com.yuanyuan.settlement.api.SettlementOpsApi.DropshipBackfillResult;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** 直发成本补记接口（平台 SPI S7，platform-spi #901）：权限声明、理由必填、补记与审计同一事务。 */
class DropshipCostAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-11-21T00:00:00Z");

    final SettlementOpsApi ops = mock(SettlementOpsApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final PlatformTransactionManager txm = mock(PlatformTransactionManager.class);
    final DropshipCostAdminController controller =
            new DropshipCostAdminController(ops, audit, new TransactionTemplate(txm));

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.setRemoteAddr("10.0.0.6");
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.ADMIN,
                                5L,
                                1L,
                                "fin",
                                Set.of("inventory:opening-balance"),
                                NOW,
                                NOW,
                                1L));
        return http;
    }

    @Test
    void requiresTheOpeningBalancePermission() {
        RequirePermission p = DropshipCostAdminController.class.getAnnotation(RequirePermission.class);
        assertThat(p.value()).containsExactly(Permissions.INVENTORY_OPENING_BALANCE);
    }

    @Test
    void backfillsAndAuditsInTheSameTransaction() {
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(ops.postPendingDropshipCosts(NOW)).thenReturn(new DropshipBackfillResult(2, 3, 3, 1, 0));

        var r = controller.backfill(
                new DropshipCostAdminController.DropshipBackfillRequest(" flag opened ", NOW), admin());
        assertThat(r.packagesPosted()).isEqualTo(3);
        assertThat(r.journals()).isEqualTo(3);
        assertThat(r.pendingPackages()).isZero();

        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit).record(a.capture());
        assertThat(a.getValue().action()).isEqualTo("settlement:dropship-cost:backfill");
        assertThat(a.getValue().accountId()).isEqualTo(5L);
        assertThat(a.getValue().reason()).isEqualTo("flag opened");
        assertThat(a.getValue().detail()).containsEntry("journals", 3).containsEntry("deliveries", 2);
    }

    @Test
    void reasonIsRequired() {
        assertThatThrownBy(() -> controller.backfill(null, admin()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT);
        assertThatThrownBy(() -> controller.backfill(
                        new DropshipCostAdminController.DropshipBackfillRequest(" ", null), admin()))
                .isInstanceOf(BizException.class);
        verify(ops, never()).postPendingDropshipCosts(any());
        verify(audit, never()).record(any());
    }
}
