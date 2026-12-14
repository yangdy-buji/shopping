package com.yuanyuan.web.admin.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.PrivacyAdminApi;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 后台代买家提交删除请求（中国站 cn-#63）：要隐私处理权限；买家 id 必填；操作人取当前员工。 */
class PrivacyDeleteOnBehalfControllerTest {

    static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");

    final PrivacyAdminApi privacy = mock(PrivacyAdminApi.class);
    final PrivacyAdminController controller = new PrivacyAdminController(privacy, mock(AuditApi.class));

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.ADMIN,
                                9L,
                                1L,
                                "privacy",
                                Set.of(Permissions.PRIVACY_HANDLE),
                                NOW,
                                NOW,
                                1L));
        return http;
    }

    @Test
    void requiresThePrivacyHandlePermission() throws Exception {
        RequirePermission p = PrivacyAdminController.class
                .getDeclaredMethod(
                        "deleteOnBehalf",
                        PrivacyAdminController.PrivacyDeleteOnBehalfRequest.class,
                        jakarta.servlet.http.HttpServletRequest.class)
                .getAnnotation(RequirePermission.class);
        assertThat(p.value()).containsExactly(Permissions.PRIVACY_HANDLE);
    }

    @Test
    void submitsForTheBuyerWithTheCurrentStaffAsOperator() {
        PrivacyAdminApi.PrivacyRequestDetail detail =
                new PrivacyAdminApi.PrivacyRequestDetail(null, null, null, null, 9L, false, List.of());
        when(privacy.submitDeleteOnBehalf(42L, "req-1", "监护人反映", 9L)).thenReturn(detail);

        assertThat(controller.deleteOnBehalf(
                        new PrivacyAdminController.PrivacyDeleteOnBehalfRequest(42L, "req-1", "监护人反映"), admin()))
                .isSameAs(detail);
        verify(privacy).submitDeleteOnBehalf(42L, "req-1", "监护人反映", 9L);
    }

    @Test
    void buyerIdIsRequired() {
        assertThatThrownBy(() -> controller.deleteOnBehalf(
                        new PrivacyAdminController.PrivacyDeleteOnBehalfRequest(null, "req-1", "r"), admin()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.code()));
        assertThatThrownBy(() -> controller.deleteOnBehalf(null, admin())).isInstanceOf(BizException.class);
        verifyNoInteractions(privacy);
    }
}
