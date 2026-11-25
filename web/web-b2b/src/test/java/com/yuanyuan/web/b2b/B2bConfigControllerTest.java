package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.api.B2bGuardApi;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class B2bConfigControllerTest {

    static ResponseEntity<B2bConfigController.B2bConfigView> call(Set<String> on, Map<String, String> params) {
        FeatureFlags flags = (key, ctx) -> on.contains(key);
        SysConfig config = key -> Optional.ofNullable(params.get(key));
        return new B2bConfigController(flags, config, mock(B2bGuardApi.class), new B2bVisitor(flags))
                .config(new MockHttpServletRequest());
    }

    @Test
    void everythingIsOffByDefault() {
        ResponseEntity<B2bConfigController.B2bConfigView> r = call(Set.of(), Map.of());
        assertThat(r.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(r.getBody())
                .isEqualTo(new B2bConfigController.B2bConfigView(
                        false, false, false, false, false, null, null, "2026-11", 10_485_760L, 5, false));
    }

    @Test
    void followsFlagsAndParameters() {
        var v = call(
                        Set.of("b2b.inquiry", "b2b.account", "chat.enabled", "chat.ai"),
                        Map.of(
                                "b2b.consent-version", "2027-01",
                                "b2b.upload.max-bytes", "1048576",
                                "b2b.upload.max-files", "2"))
                .getBody();
        assertThat(v.inquiryEnabled()).isTrue();
        assertThat(v.accountEnabled()).isTrue();
        assertThat(v.chatEnabled()).isTrue();
        assertThat(v.aiEnabled()).isTrue();
        // 没有真实在线坐席不显示在线
        assertThat(v.humanOnline()).isFalse();
        assertThat(v.consentVersion()).isEqualTo("2027-01");
        assertThat(v.uploadMaxBytes()).isEqualTo(1_048_576L);
        assertThat(v.uploadMaxFiles()).isEqualTo(2);
    }

    @Test
    void aiNeedsChat() {
        assertThat(call(Set.of("chat.ai"), Map.of()).getBody().aiEnabled()).isFalse();
    }

    @Test
    void siteKeyAndSignedInComeFromTheGuardAndTheSession() {
        B2bGuardApi guard = mock(B2bGuardApi.class);
        when(guard.siteKey()).thenReturn("site-key");
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.B2B_CONTACT,
                                7,
                                null,
                                null,
                                Set.of(),
                                Instant.now(),
                                Instant.now().plusSeconds(60),
                                0));
        FeatureFlags on = (key, ctx) -> true;
        var v = new B2bConfigController(on, key -> Optional.empty(), guard, new B2bVisitor(on))
                .config(http)
                .getBody();
        assertThat(v.turnstileSiteKey()).isEqualTo("site-key");
        assertThat(v.signedIn()).isTrue();
        // 账户开关关着：有会话也按匿名
        FeatureFlags off = (key, ctx) -> !"b2b.account".equals(key);
        assertThat(new B2bConfigController(off, key -> Optional.empty(), guard, new B2bVisitor(off))
                        .config(http)
                        .getBody()
                        .signedIn())
                .isFalse();
        // 员工、买家会话不算
        http.getSession()
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.BUYER,
                                7,
                                null,
                                null,
                                Set.of(),
                                Instant.now(),
                                Instant.now().plusSeconds(60),
                                0));
        assertThat(new B2bConfigController(on, key -> Optional.empty(), guard, new B2bVisitor(on))
                        .config(http)
                        .getBody()
                        .signedIn())
                .isFalse();
    }
}
