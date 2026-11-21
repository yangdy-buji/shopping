package com.yuanyuan.web.admin.growth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.BioAdminApi;
import com.yuanyuan.growth.api.BioAdminApi.BioEntryView;
import com.yuanyuan.growth.api.ChannelCouponApi;
import com.yuanyuan.growth.api.ChannelCouponApi.ChannelCouponView;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostPerformanceApi;
import com.yuanyuan.growth.api.PostPerformanceApi.AttributionModel;
import com.yuanyuan.growth.api.PostPerformanceApi.Metrics;
import com.yuanyuan.growth.api.PostPerformanceApi.PerformanceQuery;
import com.yuanyuan.growth.api.PostPerformanceApi.PostPerformance;
import com.yuanyuan.growth.api.PostPerformanceApi.VariantPerformance;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

/** 引流联动与效果的后台接口（平台 SPI 计划 G4）：权限声明、查询参数解析、视图映射（金额两位小数、id 为字符串）、写操作透传操作人并写审计。 */
class GrowthLinkageAdminControllerTest {

    static final Instant NOW = Instant.parse("2026-11-20T00:00:00Z");

    final PostPerformanceApi performance = mock(PostPerformanceApi.class);
    final BioAdminApi bio = mock(BioAdminApi.class);
    final ChannelCouponApi coupons = mock(ChannelCouponApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final AdminIdempotency idempotency = mock(AdminIdempotency.class);

    GrowthLinkageAdminControllerTest() {
        when(idempotency.run(any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(5)).get());
    }

    static MockHttpServletRequest admin() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.ADMIN, 8L, 1L, "ops", Set.of("growth:edit"), NOW, NOW, 1L));
        return http;
    }

    static String perm(Class<?> type, String method) {
        for (Method m : type.getDeclaredMethods()) {
            if (m.getName().equals(method)) {
                return m.getAnnotation(RequirePermission.class).value()[0];
            }
        }
        throw new AssertionError(method);
    }

    @Test
    void permissionsAreDeclared() {
        assertThat(perm(PostPerformanceAdminController.class, "byPost")).isEqualTo(Permissions.GROWTH_READ);
        assertThat(perm(BioAdminController.class, "list")).isEqualTo(Permissions.GROWTH_READ);
        assertThat(perm(BioAdminController.class, "create")).isEqualTo(Permissions.GROWTH_EDIT);
        assertThat(perm(BioAdminController.class, "update")).isEqualTo(Permissions.GROWTH_EDIT);
        assertThat(perm(ChannelCouponAdminController.class, "list")).isEqualTo(Permissions.GROWTH_READ);
        assertThat(perm(ChannelCouponAdminController.class, "issue")).isEqualTo(Permissions.GROWTH_EDIT);
        assertThat(perm(PostAdminController.class, "resume")).isEqualTo(Permissions.GROWTH_REVIEW);
    }

    @Test
    void performanceParsesFiltersAndFormatsMoney() {
        Metrics m = new Metrics(1200, 45, 3, 2, 7, 9, new BigDecimal("2.000"), Money.usd("55.5"), null, 1, 0);
        VariantPerformance v = new VariantPerformance(
                11L, 1L, Platform.FACEBOOK, 31L, "pv_b", "PUBLISHED", NOW, "https://fb.example/1", "VSAB12CD", m);
        LocalDate from = LocalDate.parse("2026-11-01");
        LocalDate to = LocalDate.parse("2026-11-19");
        when(performance.byPost(new PerformanceQuery(from, to, AttributionModel.FIRST, 5L, Platform.FACEBOOK, 511L)))
                .thenReturn(List.of(new PostPerformance(
                        1L,
                        "Fan",
                        "Stay cool",
                        PostStatus.PUBLISHED,
                        5L,
                        "summer26",
                        List.of(511L),
                        NOW,
                        m,
                        List.of(v))));
        PostPerformanceAdminController c = new PostPerformanceAdminController(performance);
        List<PostPerformanceAdminController.GrwPerfPost> rows = c.byPost(from, to, "first", "5", "facebook", "511");
        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.postId()).isEqualTo("1");
            assertThat(r.productIds()).containsExactly("511");
            assertThat(r.metrics().revenue()).isEqualTo("55.50");
            assertThat(r.metrics().orders()).isEqualTo("2");
            assertThat(r.metrics().margin()).isNull();
            assertThat(r.metrics().currency()).isEqualTo("USD");
            assertThat(r.variants()).singleElement().satisfies(x -> {
                assertThat(x.variantId()).isEqualTo("11");
                assertThat(x.platform()).isEqualTo("FACEBOOK");
                assertThat(x.couponCode()).isEqualTo("VSAB12CD");
                assertThat(x.metrics().linkClicks()).isEqualTo(7);
            });
        });
        assertThatThrownBy(() -> c.byPost(from, to, "nope", null, null, null))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_INVALID.code()));
        assertThatThrownBy(() -> c.byPost(from, to, null, null, "myspace", null))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_PLATFORM_INVALID.code()));
    }

    static BioEntryView entry(String status) {
        return new BioEntryView(
                91L,
                31L,
                0,
                "Fan",
                null,
                5L,
                "https://go.example/AbC123",
                511L,
                11L,
                "AUTO",
                NOW,
                null,
                status,
                true,
                1,
                NOW);
    }

    @Test
    void bioEntriesAreMappedAndWritesAudited() {
        when(bio.list(31L)).thenReturn(List.of(entry("ACTIVE")));
        when(bio.create(new BioAdminApi.CreateBioEntryCommand(
                        31L, "Shop all", null, "/search?q=fan", null, 10, null, null, 8L)))
                .thenReturn(entry("ACTIVE"));
        when(bio.update(new BioAdminApi.UpdateBioEntryCommand(91L, 1, null, null, null, null, "HIDDEN", 8L)))
                .thenReturn(entry("HIDDEN"));
        BioAdminController c = new BioAdminController(bio, audit, idempotency);
        assertThat(c.list("31")).singleElement().satisfies(e -> {
            assertThat(e.entryId()).isEqualTo("91");
            assertThat(e.productId()).isEqualTo("511");
            assertThat(e.imageAssetId()).isNull();
            assertThat(e.shortUrl()).isEqualTo("https://go.example/AbC123");
        });
        c.create(
                "31",
                new BioAdminController.GrwCreateBioRequest("Shop all", null, "/search?q=fan", null, 10, null, null),
                null,
                admin());
        assertThat(c.update(
                                "31",
                                "91",
                                new BioAdminController.GrwUpdateBioRequest(1, null, null, null, null, "HIDDEN"),
                                null,
                                admin())
                        .status())
                .isEqualTo("HIDDEN");
        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit, times(2)).record(a.capture());
        assertThat(a.getAllValues())
                .extracting(AuditApi.AuditRecordCommand::action)
                .containsExactly("growth:bio:create", "growth:bio:update");
        assertThat(a.getAllValues()).allSatisfy(x -> assertThat(x.accountId()).isEqualTo(8L));
    }

    @Test
    void couponsIssuedWithOperatorAndAudited() {
        ChannelCouponView v = new ChannelCouponView(11L, Platform.FACEBOOK, 77L, "VSAB12CD", "grw-b", 200, 3, 1);
        when(coupons.ofPost(1L)).thenReturn(List.of(v));
        when(coupons.issueForPost(new ChannelCouponApi.IssueCouponCommand(1L, 4, 77L, 8L)))
                .thenReturn(List.of(v));
        ChannelCouponAdminController c = new ChannelCouponAdminController(coupons, audit, idempotency);
        assertThat(c.list("1").items()).singleElement().satisfies(x -> {
            assertThat(x.variantId()).isEqualTo("11");
            assertThat(x.templateId()).isEqualTo("77");
            assertThat(x.redemptions()).isEqualTo(3);
            assertThat(x.platform()).isEqualTo("FACEBOOK");
        });
        assertThat(c.issue("1", new ChannelCouponAdminController.GrwIssueCouponRequest(4, "77"), null, admin())
                        .items())
                .hasSize(1);
        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit).record(a.capture());
        assertThat(a.getValue().action()).isEqualTo("growth:post:coupon");
        assertThat(a.getValue().accountId()).isEqualTo(8L);
    }
}
