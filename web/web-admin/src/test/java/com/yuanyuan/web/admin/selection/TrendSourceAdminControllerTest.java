package com.yuanyuan.web.admin.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.api.SignalImportApi;
import com.yuanyuan.selection.api.TrendSourceAdminApi;
import com.yuanyuan.selection.api.TrendSourceAdminApi.SourceView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

/** 热度来源后台接口（平台 SPI 计划 X1）：权限声明、启停与导入透传操作人并写审计、业务错误不写审计。 */
class TrendSourceAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-11-19T00:00:00Z");

    final TrendSourceAdminApi sources = mock(TrendSourceAdminApi.class);
    final SignalImportApi imports = mock(SignalImportApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final AdminIdempotency idempotency = mock(AdminIdempotency.class);
    final TrendSourceAdminController controller = new TrendSourceAdminController(sources, imports, audit, idempotency);

    TrendSourceAdminControllerTest() {
        when(idempotency.run(any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(5)).get());
    }

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.ADMIN, 8L, 1L, "ops", Set.of("selection:manage"), NOW, NOW, 1L));
        return http;
    }

    static SourceView view(boolean enabled) {
        return new SourceView(
                "youtube",
                "YouTube",
                false,
                true,
                enabled,
                List.of("VERIFY"),
                List.of("COUNT"),
                "OFFICIAL_API",
                enabled,
                30,
                true,
                BigDecimal.ONE,
                Map.of(),
                null,
                null,
                false,
                8L,
                NOW,
                null,
                null,
                null,
                1);
    }

    @Test
    void permissionsAreDeclared() throws Exception {
        assertThat(perm("list")).isEqualTo(Permissions.SELECTION_READ);
        assertThat(perm("runs", Integer.class)).isEqualTo(Permissions.SELECTION_READ);
        assertThat(perm("signals", String.class, Integer.class)).isEqualTo(Permissions.SELECTION_READ);
        assertThat(perm(
                        "update",
                        String.class,
                        TrendSourceAdminController.UpdateSourceRequest.class,
                        String.class,
                        jakarta.servlet.http.HttpServletRequest.class))
                .isEqualTo(Permissions.SELECTION_MANAGE);
        assertThat(perm(
                        "importSignals",
                        TrendSourceAdminController.ImportRequest.class,
                        String.class,
                        jakarta.servlet.http.HttpServletRequest.class))
                .isEqualTo(Permissions.SELECTION_MANAGE);
    }

    @Test
    void listCarriesTheSwitch() {
        when(sources.enabled()).thenReturn(false);
        when(sources.listSources()).thenReturn(List.of(view(false)));
        assertThat(controller.list().enabled()).isFalse();
        assertThat(controller.list().sources()).hasSize(1);
        controller.runs(null);
        verify(sources).recentRuns(50);
        controller.signals("youtube", 10);
        verify(sources).recentSignals("youtube", 10);
    }

    @Test
    void updatePassesTheOperatorAndAudits() {
        when(sources.updateSource(any())).thenReturn(view(true));
        SourceView v = controller.update(
                "youtube",
                new TrendSourceAdminController.UpdateSourceRequest(1, true, true, BigDecimal.ONE, null, null, null),
                "k1",
                admin());
        assertThat(v.enabled()).isTrue();
        ArgumentCaptor<TrendSourceAdminApi.UpdateSourceCommand> cmd =
                ArgumentCaptor.forClass(TrendSourceAdminApi.UpdateSourceCommand.class);
        verify(sources).updateSource(cmd.capture());
        assertThat(cmd.getValue().operatorId()).isEqualTo(8L);
        assertThat(cmd.getValue().complianceConfirmed()).isTrue();
        ArgumentCaptor<AuditApi.AuditRecordCommand> rec = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit).record(rec.capture());
        assertThat(rec.getValue().action()).isEqualTo("SELECTION_SOURCE_UPDATE");
        assertThat(rec.getValue().targetId()).isEqualTo("youtube");
    }

    @Test
    void businessErrorsAreNotAudited() {
        when(sources.updateSource(any())).thenThrow(new BizException(SelectionError.SEL_SOURCE_COMPLIANCE_UNCONFIRMED));
        assertThatThrownBy(() -> controller.update(
                        "youtube",
                        new TrendSourceAdminController.UpdateSourceRequest(1, true, false, null, null, null, null),
                        null,
                        admin()))
                .isInstanceOf(BizException.class);
        verify(audit, never()).record(any());
    }

    @Test
    void importUsesRowsOrCsv() {
        when(imports.importSignals(anyLong(), any())).thenReturn(new SignalImportApi.ImportResult(1, 1, 0, 0));
        when(imports.importCsv(anyLong(), any())).thenReturn(new SignalImportApi.ImportResult(2, 1, 1, 0));
        controller.importSignals(
                new TrendSourceAdminController.ImportRequest(
                        List.of(new SignalImportApi.ImportRow("neck fan", "", "")), null),
                null,
                admin());
        verify(imports).importSignals(eq(8L), any());
        SignalImportApi.ImportResult r = controller.importSignals(
                new TrendSourceAdminController.ImportRequest(null, "neck fan,,\nheated vest,,"), "k2", admin());
        assertThat(r.duplicates()).isEqualTo(1);
        verify(imports).importCsv(eq(8L), eq("neck fan,,\nheated vest,,"));
        verify(sources, never()).recentRuns(anyInt());
    }

    static String perm(String name, Class<?>... types) throws Exception {
        Method m = TrendSourceAdminController.class.getDeclaredMethod(name, types);
        return m.getAnnotation(RequirePermission.class).value()[0];
    }
}
