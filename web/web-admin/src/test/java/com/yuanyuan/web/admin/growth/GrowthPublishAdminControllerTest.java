package com.yuanyuan.web.admin.growth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.AccountLinkApi;
import com.yuanyuan.growth.api.AccountLinkApi.AccountLinkView;
import com.yuanyuan.growth.api.AccountLinkApi.ConnectLinkView;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PublishAdminApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

/** 社媒发布后台接口（平台 SPI 计划 G3）：权限声明、授权与人工发布透传操作人并写审计、视图映射。 */
class GrowthPublishAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-11-20T00:00:00Z");

    final AccountLinkApi links = mock(AccountLinkApi.class);
    final PublishAdminApi publish = mock(PublishAdminApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final AdminIdempotency idempotency = mock(AdminIdempotency.class);
    final GrowthPublishAdminController controller =
            new GrowthPublishAdminController(links, publish, audit, idempotency);

    GrowthPublishAdminControllerTest() {
        when(idempotency.run(any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(5)).get());
    }

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.ADMIN, 8L, 1L, "ops", Set.of("growth:account"), NOW, NOW, 1L));
        return http;
    }

    static AccountLinkView link(String code, String status) {
        return new AccountLinkView(code, code, code.equals("ayrshare"), true, status, "ref", "vsmall", NOW, NOW, null);
    }

    static String perm(String method) {
        for (Method m : GrowthPublishAdminController.class.getDeclaredMethods()) {
            if (m.getName().equals(method)) {
                return m.getAnnotation(RequirePermission.class).value()[0];
            }
        }
        throw new AssertionError(method);
    }

    @Test
    void permissionsAreDeclared() {
        assertThat(perm("links")).isEqualTo(Permissions.GROWTH_READ);
        assertThat(perm("status")).isEqualTo(Permissions.GROWTH_READ);
        assertThat(perm("connect")).isEqualTo(Permissions.GROWTH_ACCOUNT);
        assertThat(perm("complete")).isEqualTo(Permissions.GROWTH_ACCOUNT);
        assertThat(perm("sync")).isEqualTo(Permissions.GROWTH_ACCOUNT);
        assertThat(perm("manualPublished")).isEqualTo(Permissions.GROWTH_EDIT);
    }

    @Test
    void linkOperationsPassTheOperatorAndAreAudited() {
        when(links.links(31L)).thenReturn(List.of(link("ayrshare", "LINKED"), link("zernio", "NONE")));
        when(links.connectLink(31L, "zernio", 8L)).thenReturn(new ConnectLinkView("https://z.example/oauth", null));
        when(links.completeLink(31L, "zernio", "st", "acc", 8L)).thenReturn(List.of(link("zernio", "LINKED")));
        when(links.syncLinks(31L, 8L)).thenReturn(List.of(link("ayrshare", "LINKED")));

        assertThat(controller.links("31"))
                .extracting(GrowthPublishAdminController.GrwAccountLink::status)
                .containsExactly("LINKED", "NONE");
        assertThat(controller.connect("31", "zernio", admin()).url()).isEqualTo("https://z.example/oauth");
        assertThat(controller
                        .complete(
                                "31",
                                "zernio",
                                new GrowthPublishAdminController.GrwCompleteLinkRequest("st", "acc"),
                                admin())
                        .getFirst()
                        .status())
                .isEqualTo("LINKED");
        assertThat(controller.sync("31", admin())).hasSize(1);
        ArgumentCaptor<AuditApi.AuditRecordCommand> c = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit, org.mockito.Mockito.times(3)).record(c.capture());
        assertThat(c.getAllValues())
                .extracting(AuditApi.AuditRecordCommand::action)
                .containsExactly("growth:account:link-start", "growth:account:link", "growth:account:link-sync");
        assertThat(c.getAllValues()).allSatisfy(a -> assertThat(a.accountId()).isEqualTo(8L));
    }

    @Test
    void statusAndManualPublished() {
        when(publish.status())
                .thenReturn(new PublishAdminApi.PublishStatusView(
                        true, List.of(Platform.PINTEREST), List.of("ayrshare", "zernio")));
        when(publish.markManualPublished(11L, "https://www.pinterest.com/pin/1/", 8L))
                .thenReturn(
                        new PublishAdminApi.VariantPublishResult(11L, "PUBLISHED", "https://www.pinterest.com/pin/1/"));
        GrowthPublishAdminController.GrwPublishStatus s = controller.status();
        assertThat(s.platformsEnabled()).containsExactly("PINTEREST");
        assertThat(s.providers()).containsExactly("ayrshare", "zernio");
        GrowthPublishAdminController.GrwManualPublished r = controller.manualPublished(
                "11",
                new GrowthPublishAdminController.GrwManualPublishedRequest("https://www.pinterest.com/pin/1/"),
                "k1",
                admin());
        assertThat(r.variantId()).isEqualTo("11");
        assertThat(r.publishStatus()).isEqualTo("PUBLISHED");
        verify(audit).record(any());
    }
}
