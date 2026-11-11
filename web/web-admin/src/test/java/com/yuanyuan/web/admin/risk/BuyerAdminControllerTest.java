package com.yuanyuan.web.admin.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.BuyerAdminApi;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

/** 买家账号管理接口（变更 iteration-5 #700–#704）：参数转换、id 字符串化、幂等键取请求体或请求头、操作人取会话。 */
class BuyerAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-11-11T00:00:00Z");
    final BuyerAdminApi api = mock(BuyerAdminApi.class);
    final BuyerAdminController controller = new BuyerAdminController(api);

    static BuyerAdminApi.BuyerAdminView view(String status) {
        return new BuyerAdminApi.BuyerAdminView(
                2_100_000_000_000_000_001L, "j***@example.com", "Jane", status, "ACTIVE", "OTP", NOW, null, 3);
    }

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.ADMIN, 9L, 1L, "ops", Set.of("*"), NOW, NOW, 1L));
        return http;
    }

    @Test
    void searchMapsFiltersAndStringifiesIds() {
        when(api.search(any(), any())).thenReturn(PageResult.of(List.of(view("NORMAL")), 1, new PageQuery(1, 20)));
        var r = controller.search(new BuyerAdminController.BuyerSearchRequest(" Jane@Example.com ", " 12 ", "", 1, 20));
        assertThat(r.items()).singleElement().satisfies(i -> {
            assertThat(i.userId()).isEqualTo("2100000000000000001");
            assertThat(i.maskedEmail()).isEqualTo("j***@example.com");
        });
        ArgumentCaptor<BuyerAdminApi.BuyerSearchQuery> q =
                ArgumentCaptor.forClass(BuyerAdminApi.BuyerSearchQuery.class);
        verify(api).search(q.capture(), any());
        assertThat(q.getValue()).isEqualTo(new BuyerAdminApi.BuyerSearchQuery("Jane@Example.com", 12L, null));
        assertThatThrownBy(() ->
                        controller.search(new BuyerAdminController.BuyerSearchRequest(null, "abc", null, null, null)))
                .isInstanceOf(BizException.class);
        controller.search(null);
        verify(api, org.mockito.Mockito.times(2)).search(q.capture(), any());
        assertThat(q.getValue()).isEqualTo(new BuyerAdminApi.BuyerSearchQuery(null, null, null));
    }

    @Test
    void detailBanAndUnbanPassOperatorReasonVersionAndIdempotencyKey() {
        when(api.get(7L))
                .thenReturn(new BuyerAdminApi.BuyerAdminDetail(
                        view("BANNED"),
                        List.of(new BuyerAdminApi.BuyerAuditEntry("user:buyer:ban", "fraud", 9L, NOW))));
        var d = controller.detail("7");
        assertThat(d.history())
                .singleElement()
                .satisfies(h -> assertThat(h.operatorId()).isEqualTo("9"));
        assertThatThrownBy(() -> controller.detail("x")).isInstanceOf(BizException.class);

        when(api.ban(any())).thenReturn(view("BANNED"));
        assertThat(controller
                        .ban("7", new BuyerAdminController.BuyerStatusRequest("fraud", 3, null), "idem-1", admin())
                        .status())
                .isEqualTo("BANNED");
        ArgumentCaptor<BuyerAdminApi.BuyerStatusCommand> c =
                ArgumentCaptor.forClass(BuyerAdminApi.BuyerStatusCommand.class);
        verify(api).ban(c.capture());
        assertThat(c.getValue()).isEqualTo(new BuyerAdminApi.BuyerStatusCommand("idem-1", 7L, "fraud", 3, 9L));

        when(api.unban(any())).thenReturn(view("NORMAL"));
        controller.unban("7", new BuyerAdminController.BuyerStatusRequest("appeal", null, "r-2"), "idem-2", admin());
        verify(api).unban(c.capture());
        assertThat(c.getValue().requestId()).isEqualTo("r-2");
        controller.unban("7", null, null, admin());
        verify(api, org.mockito.Mockito.times(2)).unban(c.capture());
        assertThat(c.getValue().reason()).isNull();
    }
}
