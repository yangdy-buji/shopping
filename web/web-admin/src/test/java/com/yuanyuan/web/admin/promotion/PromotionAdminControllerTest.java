package com.yuanyuan.web.admin.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.promotion.api.AudienceRule;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CodeKind;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.CouponValidity;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.promotion.api.PromotionStatus;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.TemplateStatus;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.api.ValidityType;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoMoney;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoScope;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoTier;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PromotionAdminControllerTest {

    final PromotionAdminApi api = mock(PromotionAdminApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final PromotionAdminController controller =
            new PromotionAdminController(api, audit, new TransactionTemplate(mock(PlatformTransactionManager.class)));
    final MockHttpServletRequest http = new MockHttpServletRequest();
    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    static final ScopeRule ALL = new ScopeRule(null, Set.of(1L), null, null, null, null, null, null, null, false, true);

    @BeforeEach
    void login() {
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.ADMIN, 7L, 1L, "ops", Set.of("*"), NOW, NOW, 1L));
    }

    static PromoMoney m(String a) {
        return new PromoMoney(a, "USD");
    }

    PromotionAdminApi.PromotionView view(PromotionType type) {
        return new PromotionAdminApi.PromotionView(
                5L,
                1L,
                type,
                "P",
                ALL,
                type == PromotionType.ORDER_THRESHOLD
                        ? new ThresholdRules(List.of(new Tier(Money.usd("100"), Money.usd("10"))))
                        : null,
                type == PromotionType.FREE_SHIPPING ? new FreeShippingRule(Money.usd("35"), Set.of("STANDARD")) : null,
                null,
                true,
                false,
                null,
                0,
                "v1",
                NOW,
                null,
                Money.usd("100"),
                Money.usd("10"),
                Bearer.PLATFORM,
                PromotionStatus.ACTIVE,
                2);
    }

    @Test
    void promotionsCrudAndStatusAreAudited() {
        when(api.savePromotion(any())).thenReturn(5L);
        when(api.getPromotion(1L, 5L)).thenReturn(view(PromotionType.ORDER_THRESHOLD));
        when(api.listPromotions(any(), any()))
                .thenReturn(new PageResult<>(List.of(view(PromotionType.FREE_SHIPPING)), 1, 1, 20));
        PromotionAdminDtos.PromotionRequest req = new PromotionAdminDtos.PromotionRequest(
                null,
                "ORDER_THRESHOLD",
                "Save",
                new PromoScope(List.of("1"), null, List.of(" "), null, null, null, true),
                List.of(new PromoTier(m("100.00"), m("10.00"))),
                null,
                null,
                null,
                NOW,
                null,
                m("100.00"),
                "PLATFORM",
                "v1");
        assertThat(controller.createPromotion(req, "idem-12345678", http).id()).isEqualTo("5");
        ArgumentCaptor<PromotionAdminApi.PromotionUpsertCommand> cmd =
                ArgumentCaptor.forClass(PromotionAdminApi.PromotionUpsertCommand.class);
        verify(api).savePromotion(cmd.capture());
        assertThat(cmd.getValue().requestId()).isEqualTo("idem-12345678");
        assertThat(cmd.getValue().thresholdRules().tiers()).hasSize(1);
        assertThat(cmd.getValue().scope().categoryIds()).containsExactly(1L);
        assertThat(cmd.getValue().scope().includeServices()).isTrue();
        assertThat(cmd.getValue().includeSalePrice()).isTrue();

        PromotionAdminDtos.PromotionRequest fs = new PromotionAdminDtos.PromotionRequest(
                "r1",
                "FREE_SHIPPING",
                "FS",
                null,
                null,
                m("35"),
                List.of("STANDARD"),
                false,
                NOW,
                null,
                null,
                "SELLER",
                null);
        controller.updatePromotion("5", fs, null, http);
        verify(api, times(2)).savePromotion(cmd.capture());
        assertThat(cmd.getValue().freeShippingRule().threshold()).isEqualTo(Money.usd("35"));
        assertThat(cmd.getValue().id()).isEqualTo(5L);

        assertThat(controller.getPromotion("5").tiers()).hasSize(1);
        PromotionAdminDtos.PromotionItem item =
                controller.listPromotions(null, "ACTIVE", null, 1, 20).items().getFirst();
        assertThat(item.freeShippingThreshold().amount()).isEqualTo("35.00");
        assertThat(item.shippingMethods()).containsExactly("STANDARD");

        controller.changePromotionStatus("5", new PromotionAdminDtos.PromoStatusRequest("PAUSED"), http);
        verify(api).changePromotionStatus(1L, 5L, PromotionStatus.PAUSED, 7L);
        verify(audit, times(3)).record(any());
        assertThatThrownBy(() ->
                        controller.changePromotionStatus("5", new PromotionAdminDtos.PromoStatusRequest(null), http))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() ->
                        controller.changePromotionStatus("5", new PromotionAdminDtos.PromoStatusRequest("NOPE"), http))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.getPromotion("x")).isInstanceOf(BizException.class);
    }

    @Test
    void templatesCrudStatus() {
        PromotionAdminApi.CouponTemplateView tv = new PromotionAdminApi.CouponTemplateView(
                9L,
                1L,
                "T",
                CouponType.PERCENT_OFF,
                CouponPurpose.MARKETING,
                null,
                new BigDecimal("10.00"),
                Money.usd("20"),
                Money.usd("0"),
                ALL,
                new CouponValidity(ValidityType.RELATIVE, null, null, 30),
                null,
                3,
                1,
                Distribution.CLAIM,
                new AudienceRule(true, Set.of(), true),
                true,
                true,
                Money.usd("500"),
                Money.usd("0"),
                "v1",
                Bearer.PLATFORM,
                TemplateStatus.ACTIVE,
                1);
        when(api.saveTemplate(any())).thenReturn(9L);
        when(api.getTemplate(1L, 9L)).thenReturn(tv);
        when(api.listTemplates(any(), any())).thenReturn(new PageResult<>(List.of(tv), 1, 1, 20));
        PromotionAdminDtos.PromoTemplateRequest req = new PromotionAdminDtos.PromoTemplateRequest(
                null,
                "T",
                "PERCENT_OFF",
                null,
                null,
                "10",
                m("20"),
                null,
                null,
                "RELATIVE",
                null,
                null,
                30,
                null,
                null,
                "CLAIM",
                true,
                null,
                null,
                m("500"),
                null,
                "v1",
                true);
        assertThat(controller.createTemplate(req, null, http).id()).isEqualTo("9");
        ArgumentCaptor<PromotionAdminApi.CouponTemplateUpsertCommand> cmd =
                ArgumentCaptor.forClass(PromotionAdminApi.CouponTemplateUpsertCommand.class);
        verify(api).saveTemplate(cmd.capture());
        assertThat(cmd.getValue().percentOff()).isEqualByComparingTo("10");
        assertThat(cmd.getValue().audience().newBuyerOnly()).isTrue();
        assertThat(cmd.getValue().validity().days()).isEqualTo(30);
        assertThat(cmd.getValue().perUserLimit()).isEqualTo(1);
        assertThat(cmd.getValue().stackWithThreshold()).isTrue();
        assertThat(cmd.getValue().crossSeller()).isTrue();
        controller.updateTemplate(
                "9",
                new PromotionAdminDtos.PromoTemplateRequest(
                        "r",
                        "T",
                        "AMOUNT_OFF",
                        "MARKETING",
                        m("5"),
                        null,
                        null,
                        m("10"),
                        null,
                        null,
                        null,
                        null,
                        null,
                        10,
                        2,
                        "CODE",
                        false,
                        false,
                        false,
                        null,
                        "SELLER",
                        null,
                        null),
                "k",
                http);
        verify(api, times(2)).saveTemplate(cmd.capture());
        assertThat(cmd.getValue().validity()).isNull();
        assertThat(cmd.getValue().audience()).isNull();
        PromotionAdminDtos.PromoTemplateItem item = controller.getTemplate("9");
        assertThat(item.newBuyerOnly()).isTrue();
        assertThat(item.percentOff()).isEqualTo("10");
        assertThat(controller
                        .listTemplates("PERCENT_OFF", "CLAIM", "ACTIVE", "t", 1, 20)
                        .total())
                .isEqualTo(1);
        controller.changeTemplateStatus("9", new PromotionAdminDtos.PromoStatusRequest("ACTIVE"), http);
        verify(api).changeTemplateStatus(1L, 9L, TemplateStatus.ACTIVE, 7L);
        assertThatThrownBy(
                        () -> controller.changeTemplateStatus("9", new PromotionAdminDtos.PromoStatusRequest(""), http))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> PromotionAdminDtos.money(new PromoMoney("1.234", "USD")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> PromotionAdminDtos.money(new PromoMoney("1", "EUR")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> PromotionAdminDtos.decimal("abc")).isInstanceOf(BizException.class);
        assertThat(PromotionAdminDtos.decimal(" ")).isNull();
        assertThat(PromotionAdminDtos.optionalId("")).isNull();
        assertThat(PromotionAdminDtos.PromoScope.of(null)).isNull();
    }

    @Test
    void issueCouponsCodesAndStats() {
        when(api.issue(any())).thenReturn(new PromotionAdminApi.IssueBatchView("B1", 2, 0, 0, "PENDING"));
        when(api.getIssueBatch(1L, "B1")).thenReturn(new PromotionAdminApi.IssueBatchView("B1", 2, 2, 0, "DONE"));
        assertThat(controller
                        .issue(
                                new PromotionAdminDtos.PromoIssueRequest(
                                        "B1", "9", List.of("11", "12"), null, null, true),
                                http)
                        .status())
                .isEqualTo("PENDING");
        controller.issue(new PromotionAdminDtos.PromoIssueRequest("B2", "9", null, "11", "C1", null), http);
        ArgumentCaptor<PromotionAdminApi.IssueCommand> issue =
                ArgumentCaptor.forClass(PromotionAdminApi.IssueCommand.class);
        verify(api, times(2)).issue(issue.capture());
        assertThat(issue.getAllValues().get(0).target()).isInstanceOf(PromotionAdminApi.IssueTarget.BuyerList.class);
        assertThat(issue.getAllValues().get(1).target()).isInstanceOf(PromotionAdminApi.IssueTarget.Single.class);
        controller.issue(new PromotionAdminDtos.PromoIssueRequest("B3", "9", null, " ", null, null), http);
        assertThat(controller.getIssue("B1").issued()).isEqualTo(2);
        // 上传文件发券（变更 iteration-4 #385）
        controller.issue(
                new PromotionAdminDtos.PromoIssueRequest(
                        "B4", "9", null, null, null, null, " promotion/issue-list/2026/11/a.csv "),
                http);
        verify(api, times(4)).issue(issue.capture());
        assertThat(issue.getValue().target())
                .isEqualTo(new PromotionAdminApi.IssueTarget.UploadedFile("promotion/issue-list/2026/11/a.csv"));

        BuyerCouponApi.CouponView cv = new BuyerCouponApi.CouponView(
                3L,
                9L,
                "C",
                CouponType.AMOUNT_OFF,
                CouponPurpose.COMPENSATION,
                CouponSource.COMPENSATION,
                Money.usd("5"),
                null,
                null,
                Money.usd("0"),
                "Sitewide",
                NOW,
                NOW,
                CouponStatus.AVAILABLE,
                null,
                "v1",
                false);
        when(api.listCoupons(eq(1L), eq(11L), eq(null), any())).thenReturn(new PageResult<>(List.of(cv), 1, 1, 20));
        assertThat(controller.coupons("11", null, 1, 20).items().getFirst().purpose())
                .isEqualTo("COMPENSATION");
        controller.voidCoupon("3", new PromotionAdminDtos.PromoVoidRequest("dup"), http);
        controller.voidCoupon("3", null, http);
        verify(api).voidCoupon(1L, 3L, "dup", 7L);

        when(api.generateCodes(any())).thenReturn(new PromotionAdminApi.CodeBatchView("K1", 3, "/x.csv"));
        assertThat(controller
                        .generateCodes(
                                new PromotionAdminDtos.PromoGenerateCodesRequest(
                                        "K1", "9", "ONE_TIME", null, 3, null, null),
                                http)
                        .downloadUrl())
                .isEqualTo("/x.csv");
        when(api.listCodes(eq(1L), eq(9L), any()))
                .thenReturn(new PageResult<>(
                        List.of(new PromotionAdminApi.PromoCodeView(
                                4L,
                                9L,
                                "ABC",
                                CodeKind.PUBLIC,
                                "K1",
                                10,
                                1,
                                Money.usd("50"),
                                Money.usd("3"),
                                "ACTIVE")),
                        1,
                        1,
                        20));
        assertThat(controller.listCodes("9", 1, 20).items().getFirst().code()).isEqualTo("ABC");
        when(api.listBatchCodes(1L, "K1")).thenReturn(List.of("AAA", "BBB"));
        assertThat(controller.downloadCodes("K1", http).getBody()).isEqualTo("code\nAAA\nBBB\n");
        controller.disableCode("4", http);
        verify(api).disableCode(1L, 4L, 7L);

        when(api.stats(any()))
                .thenReturn(new PromotionAdminApi.PromotionStatsView(
                        2,
                        Money.usd("10"),
                        Money.usd("8"),
                        Money.zero(),
                        Money.zero(),
                        new BigDecimal("0.2000"),
                        3,
                        2,
                        Money.usd("10"),
                        0,
                        0,
                        Money.zero()));
        PromotionAdminDtos.PromoStatsItem stats =
                controller.stats("PROMOTION", "5", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        assertThat(stats.refundRate()).isEqualTo("0.2000");
        assertThat(stats.discountTotal().amount()).isEqualTo("10.00");
        verify(audit, times(9)).record(any());
        verify(api).listCoupons(anyLong(), eq(11L), eq(null), eq(new PageQuery(1, 20)));
    }
}
