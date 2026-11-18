package com.yuanyuan.web.admin.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.SpiPackageStateApi;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.observe.RecentCalls;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.runtime.plugin.SpiPackageStates;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 扩展与接入接口（平台 SPI 计划 R6，变更 platform-spi #270–#279）：权限声明、关键包二次确认、加载失败的包不能启停、未变化不记审计。 */
class SpiAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-11-17T00:00:00Z");

    final SpiInvoker spi = mock(SpiInvoker.class);
    final SpiPackageStates states = mock(SpiPackageStates.class);
    final SpiPackageStateApi store = mock(SpiPackageStateApi.class);
    final BizIdentityApi identities = mock(BizIdentityApi.class);
    final AuditApi audit = mock(AuditApi.class);

    @SuppressWarnings("unchecked")
    final org.springframework.beans.factory.ObjectProvider<com.yuanyuan.spi.runtime.ext.PlatformDefaultPackage>
            platform = mock(org.springframework.beans.factory.ObjectProvider.class);

    final SpiAdminController controller = new SpiAdminController(
            platform,
            spi,
            states,
            store,
            identities,
            audit,
            new TransactionTemplate(mock(PlatformTransactionManager.class)));

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.ADMIN, 8L, 1L, "ops", Set.of("spi:manage"), NOW, NOW, 1L));
        return http;
    }

    static PackageStatus status(String code, boolean critical, PackageStatus.State state) {
        return new PackageStatus(code, "1.0.0", code, "connector", critical, state, List.of(), null, NOW);
    }

    private static String[] permissionOf(String method) {
        for (Method m : SpiAdminController.class.getDeclaredMethods()) {
            if (m.getName().equals(method)) {
                return m.getAnnotation(RequirePermission.class).value();
            }
        }
        throw new AssertionError(method);
    }

    @Test
    void readsNeedSpiReadAndWritesNeedTheirOwnPermissions() {
        assertThat(permissionOf("packages")).containsExactly(Permissions.SPI_READ);
        assertThat(permissionOf("identities")).containsExactly(Permissions.SPI_READ);
        assertThat(permissionOf("identityConfig")).containsExactly(Permissions.SPI_READ);
        assertThat(permissionOf("disable")).containsExactly(Permissions.SPI_MANAGE);
        assertThat(permissionOf("enable")).containsExactly(Permissions.SPI_MANAGE);
        assertThat(permissionOf("createIdentity")).containsExactly(Permissions.BIZ_IDENTITY_MANAGE);
        assertThat(permissionOf("disableIdentity")).containsExactly(Permissions.BIZ_IDENTITY_MANAGE);
        assertThat(permissionOf("enableIdentity")).containsExactly(Permissions.BIZ_IDENTITY_MANAGE);
    }

    @Test
    void aCriticalPackageNeedsItsCodeTypedToBeDisabled() {
        when(spi.packages()).thenReturn(List.of(status("stripe", true, PackageStatus.State.ACTIVE)));
        when(spi.recentCalls(anyString())).thenReturn(RecentCalls.Stats.EMPTY);
        assertThatThrownBy(() -> controller.disable("stripe", null, admin()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT));
        assertThatThrownBy(() -> controller.disable(
                        "stripe", new SpiAdminController.SpiPackageActionRequest("strip", null), admin()))
                .isInstanceOf(BizException.class);
        verify(store, never()).setDisabled(anyString(), anyBoolean(), anyLong());

        when(store.setDisabled("stripe", true, 8L))
                .thenReturn(new SpiPackageStateApi.Change("stripe", Set.of(), Set.of("stripe"), 1));
        var item = controller.disable(
                "stripe", new SpiAdminController.SpiPackageActionRequest("stripe", "incident 42"), admin());
        assertThat(item.disabledInConfig()).isTrue();
        verify(audit).record(any());
        verify(states).reconcile();
    }

    @Test
    void failedOrUnknownPackagesCannotBeToggledAndNoOpChangesAreNotAudited() {
        when(spi.packages())
                .thenReturn(List.of(
                        status("broken", false, PackageStatus.State.FAILED),
                        status("template", false, PackageStatus.State.ACTIVE)));
        when(spi.recentCalls(anyString())).thenReturn(RecentCalls.Stats.EMPTY);
        assertThatThrownBy(() -> controller.enable("broken", null, admin()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_CONFLICT));
        assertThatThrownBy(() -> controller.disable("nope", null, admin()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_NOT_FOUND));

        when(store.setDisabled("template", false, 8L))
                .thenReturn(new SpiPackageStateApi.Change("template", Set.of(), Set.of(), 3));
        controller.enable("template", null, admin());
        verify(audit, never()).record(any());
    }

    /** 平台默认包（R3，挂根身份 2c）列在最前，固定启用，不能停用。 */
    @Test
    void thePlatformDefaultPackageIsListedAsAlwaysActiveAndCannotBeDisabled() {
        when(platform.getIfAvailable()).thenReturn(com.yuanyuan.spi.runtime.ext.PlatformDefaultPackage.of(List.of()));
        when(spi.packages()).thenReturn(List.of(status("template", false, PackageStatus.State.ACTIVE)));
        when(spi.recentCalls(anyString())).thenReturn(RecentCalls.Stats.EMPTY);
        when(store.disabled()).thenReturn(Set.of());
        var list = controller.packages();
        assertThat(list).extracting(SpiAdminController.SpiPackageItem::code).containsExactly("platform", "template");
        assertThat(list.getFirst().type()).isEqualTo("platform");
        assertThat(list.getFirst().state()).isEqualTo("ACTIVE");
        assertThatThrownBy(() -> controller.disable("platform", null, admin()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_CONFLICT));
        verify(store, never()).setDisabled(anyString(), anyBoolean(), anyLong());
    }
}
