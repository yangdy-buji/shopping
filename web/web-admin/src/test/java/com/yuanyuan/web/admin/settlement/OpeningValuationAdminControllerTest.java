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
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.report.api.InventoryValuationApi;
import com.yuanyuan.report.api.InventoryValuationApi.OpeningComponent;
import com.yuanyuan.report.api.InventoryValuationApi.OpeningValuationView;
import com.yuanyuan.report.api.ReportError;
import com.yuanyuan.settlement.api.InventoryOpeningApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 期初库存估值补记接口（变更 iteration-5 #726）：权限声明、试算展示、理由必填、为 0 不记、与当前差额不一致 409 不记、补记与审计同一事务、重复补记
 * 返回 ALREADY_POSTED。
 */
class OpeningValuationAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-11-12T00:00:00Z");

    final InventoryValuationApi valuation = mock(InventoryValuationApi.class);
    final InventoryOpeningApi opening = mock(InventoryOpeningApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final PlatformTransactionManager txm = mock(PlatformTransactionManager.class);
    final OpeningValuationAdminController controller =
            new OpeningValuationAdminController(valuation, opening, audit, new TransactionTemplate(txm));

    static OpeningValuationView view(String remaining, String gap, boolean consistent) {
        boolean applicable = consistent && Money.usd(remaining).compareTo(Money.usd("0")) != 0;
        return new OpeningValuationView(
                Instant.parse("2026-11-04T05:20:16Z"),
                List.of(
                        new OpeningComponent("ADJUST", 66, "1278.000", Money.usd("100462.00")),
                        new OpeningComponent("SHIP", 18, "-24.000", Money.usd("-1200.00")),
                        new OpeningComponent("RESTORE_UNCOSTED", 11, "11.000", Money.usd("550.00"))),
                Money.usd("99812.00"),
                Money.usd("0"),
                Money.usd(remaining),
                Money.usd(gap),
                Money.usd("4.29"),
                consistent,
                applicable);
    }

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.setRemoteAddr("10.0.0.5");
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

    static OpeningValuationAdminController.OpeningValuationRequest reason(String r) {
        return new OpeningValuationAdminController.OpeningValuationRequest(r);
    }

    @Test
    void requiresTheOpeningBalancePermission() {
        RequirePermission p = OpeningValuationAdminController.class.getAnnotation(RequirePermission.class);
        assertThat(p.value()).containsExactly(Permissions.INVENTORY_OPENING_BALANCE);
    }

    @Test
    void previewShowsComponentsAndAmountsAsStrings() {
        when(valuation.openingBackfill()).thenReturn(view("99812.00", "99812.00", true));
        var p = controller.preview();
        assertThat(p.applicable()).isTrue();
        assertThat(p.remaining().amount()).isEqualTo("99812.00");
        assertThat(p.components())
                .extracting(OpeningValuationAdminController.OpeningComponentItem::kind)
                .containsExactly("ADJUST", "SHIP", "RESTORE_UNCOSTED");
        assertThat(p.components().get(0).rows()).isEqualTo("66");
        assertThat(p.components().get(1).amount().amount()).isEqualTo("-1200.00");
    }

    @Test
    void postsTheServerComputedAmountAndAuditsInTheSameTransaction() {
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(valuation.openingBackfill()).thenReturn(view("99812.00", "99812.00", true));
        when(opening.postOpeningValuation(Money.usd("99812.00")))
                .thenReturn(new InventoryOpeningApi.OpeningPostResult(InventoryOpeningApi.Outcome.POSTED, "JN1"))
                .thenReturn(
                        new InventoryOpeningApi.OpeningPostResult(InventoryOpeningApi.Outcome.ALREADY_POSTED, null));

        var r = controller.post(reason(" backfill "), admin());
        assertThat(r.outcome()).isEqualTo("POSTED");
        assertThat(r.journalNo()).isEqualTo("JN1");
        assertThat(r.amount().amount()).isEqualTo("99812.00");

        // 并发或重复提交：结算以固定来源键去重
        assertThat(controller.post(reason("again"), admin()).outcome()).isEqualTo("ALREADY_POSTED");

        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit, org.mockito.Mockito.times(2)).record(a.capture());
        AuditApi.AuditRecordCommand first = a.getAllValues().get(0);
        assertThat(first.action()).isEqualTo("settlement:opening-inventory:post");
        assertThat(first.accountId()).isEqualTo(5L);
        assertThat(first.reason()).isEqualTo("backfill");
        assertThat(first.ip()).isEqualTo("10.0.0.5");
        assertThat(first.detail()).containsEntry("outcome", "POSTED").containsEntry("amount", "99812.00");
        @SuppressWarnings("unchecked")
        Map<String, String> parts = (Map<String, String>) first.detail().get("components");
        assertThat(parts).containsEntry("SHIP", "-1200.00");
        assertThat(a.getAllValues().get(1).detail()).containsEntry("outcome", "ALREADY_POSTED");
    }

    @Test
    void reasonIsRequired() {
        assertThatThrownBy(() -> controller.post(null, admin()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT);
        assertThatThrownBy(() -> controller.post(reason("  "), admin())).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.post(reason("x".repeat(256)), admin()))
                .isInstanceOf(BizException.class);
        verify(valuation, never()).openingBackfill();
        verify(opening, never()).postOpeningValuation(any());
    }

    @Test
    void nothingToPostWhenRemainingIsZero() {
        when(valuation.openingBackfill()).thenReturn(view("0", "0", true));
        var r = controller.post(reason("noop"), admin());
        assertThat(r.outcome()).isEqualTo("NOTHING");
        assertThat(r.journalNo()).isNull();
        verify(opening, never()).postOpeningValuation(any());
        verify(audit, never()).record(any());
    }

    @Test
    void inconsistentAssessmentIsRejectedWithoutPosting() {
        when(valuation.openingBackfill()).thenReturn(view("99812.00", "99912.00", false));
        assertThatThrownBy(() -> controller.post(reason("try"), admin()))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException b = (BizException) e;
                    assertThat(b.errorCode()).isEqualTo(ReportError.REPORT_OPENING_VALUATION_MISMATCH);
                    assertThat(b.details())
                            .containsEntry("remaining", "99812.00")
                            .containsEntry("currentGap", "99912.00");
                });
        verify(opening, never()).postOpeningValuation(any());
        verify(audit, never()).record(any());
    }
}
