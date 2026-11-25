package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.api.B2bGuardApi;
import com.yuanyuan.chat.api.ChatPresenceApi;
import com.yuanyuan.chat.api.ChatPresenceApi.BusinessHoursView;
import com.yuanyuan.chat.api.ChatPresenceApi.DayHours;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class B2bConfigControllerTest {

    static ResponseEntity<B2bConfigController.B2bConfigView> call(Set<String> on, Map<String, String> params) {
        FeatureFlags flags = (key, ctx) -> on.contains(key);
        SysConfig config = key -> Optional.ofNullable(params.get(key));
        return call(flags, config, false, null);
    }

    static ResponseEntity<B2bConfigController.B2bConfigView> call(
            FeatureFlags flags, SysConfig config, boolean online, BusinessHoursView hours) {
        ChatPresenceApi presence = mock(ChatPresenceApi.class);
        when(presence.humanOnline()).thenReturn(online);
        when(presence.businessHours()).thenReturn(hours);
        return new B2bConfigController(
                        flags,
                        config,
                        mock(B2bGuardApi.class),
                        new B2bVisitor(flags),
                        presence,
                        () -> flags.isOn("chat.ai"),
                        Duration.ofSeconds(5))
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
    void humanStateAndHoursComeFromChatOnlyWhenItIsOn() {
        Instant next = Instant.parse("2026-11-30T01:00:00Z");
        BusinessHoursView hours =
                new BusinessHoursView("Asia/Shanghai", List.of(new DayHours("MON", "09:00", "18:00")), next);
        var on = call((k, c) -> k.equals("chat.enabled"), k -> Optional.empty(), true, hours)
                .getBody();
        assertThat(on.humanOnline()).isTrue();
        assertThat(on.businessHours())
                .isEqualTo(new B2bConfigController.B2bBusinessHours(
                        "Asia/Shanghai",
                        List.of(new B2bConfigController.B2bBusinessDay("MON", "09:00", "18:00")),
                        next));
        var off = call((k, c) -> false, k -> Optional.empty(), true, hours).getBody();
        assertThat(off.humanOnline()).isFalse();
        assertThat(off.businessHours()).isNull();
    }

    /** 站点每个页面都调 /config：人工状态与接待时间本进程留一会儿；开关不缓存。 */
    @Test
    void humanStateIsCachedButTheSwitchIsNot() {
        ChatPresenceApi presence = mock(ChatPresenceApi.class);
        when(presence.humanOnline()).thenReturn(true);
        Set<String> on = new HashSet<>(Set.of("chat.enabled"));
        FeatureFlags flags = (key, ctx) -> on.contains(key);
        B2bConfigController cached = controller(flags, presence, Duration.ofMinutes(1));
        MockHttpServletRequest http = new MockHttpServletRequest();
        assertThat(cached.config(http).getBody().humanOnline()).isTrue();
        when(presence.humanOnline()).thenReturn(false);
        assertThat(cached.config(http).getBody().humanOnline()).isTrue();
        verify(presence, times(1)).humanOnline();
        verify(presence, times(1)).businessHours();
        on.clear();
        assertThat(cached.config(http).getBody().humanOnline()).isFalse();

        on.add("chat.enabled");
        B2bConfigController expired = controller(flags, presence, Duration.ZERO);
        expired.config(http);
        expired.config(http);
        verify(presence, times(3)).humanOnline();
    }

    /** 库慢的时候不排队：有人在刷新，其余的先拿上一次的。 */
    @Test
    void whileOneRequestRefreshesTheOthersGetThePreviousAnswer() throws Exception {
        ChatPresenceApi presence = mock(ChatPresenceApi.class);
        when(presence.humanOnline()).thenReturn(true);
        B2bConfigController c = controller((key, ctx) -> key.equals("chat.enabled"), presence, Duration.ZERO);
        assertThat(c.config(new MockHttpServletRequest()).getBody().humanOnline())
                .isTrue();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(presence.humanOnline()).thenAnswer(i -> {
            entered.countDown();
            release.await(20, TimeUnit.SECONDS);
            return false;
        });
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Boolean> slow = pool.submit(
                    () -> c.config(new MockHttpServletRequest()).getBody().humanOnline());
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(c.config(new MockHttpServletRequest()).getBody().humanOnline())
                    .isTrue();
            release.countDown();
            assertThat(slow.get(10, TimeUnit.SECONDS)).isFalse();
        }
    }

    private static B2bConfigController controller(FeatureFlags flags, ChatPresenceApi presence, Duration ttl) {
        return new B2bConfigController(
                flags,
                key -> Optional.empty(),
                mock(B2bGuardApi.class),
                new B2bVisitor(flags),
                presence,
                () -> false,
                ttl);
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
        var v = new B2bConfigController(
                        on,
                        key -> Optional.empty(),
                        guard,
                        new B2bVisitor(on),
                        mock(ChatPresenceApi.class),
                        () -> false,
                        Duration.ofSeconds(5))
                .config(http)
                .getBody();
        assertThat(v.turnstileSiteKey()).isEqualTo("site-key");
        assertThat(v.signedIn()).isTrue();
        // 账户开关关着：有会话也按匿名
        FeatureFlags off = (key, ctx) -> !"b2b.account".equals(key);
        assertThat(new B2bConfigController(
                                off,
                                key -> Optional.empty(),
                                guard,
                                new B2bVisitor(off),
                                mock(ChatPresenceApi.class),
                                () -> false,
                                Duration.ofSeconds(5))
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
        assertThat(new B2bConfigController(
                                on,
                                key -> Optional.empty(),
                                guard,
                                new B2bVisitor(on),
                                mock(ChatPresenceApi.class),
                                () -> false,
                                Duration.ofSeconds(5))
                        .config(http)
                        .getBody()
                        .signedIn())
                .isFalse();
    }
}
