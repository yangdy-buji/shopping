package com.yuanyuan.web.buyer.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponTab;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.PromotionType;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

class CouponControllerTest {

    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    final BuyerCouponApi api = mock(BuyerCouponApi.class);
    final CouponController controller = new CouponController(api);

    static MockHttpServletRequest buyer() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, 42L, null, "b", Set.of(), NOW, NOW, 1L));
        http.setCookies(new Cookie("SHOP_DID", "dev-1"));
        return http;
    }

    static BuyerCouponApi.CouponView view() {
        return new BuyerCouponApi.CouponView(
                3L,
                9L,
                "C",
                CouponType.PERCENT_OFF,
                CouponPurpose.MARKETING,
                CouponSource.CLAIM,
                null,
                new BigDecimal("10.00"),
                Money.usd("20"),
                Money.usd("50"),
                "Sitewide",
                NOW,
                NOW,
                CouponStatus.AVAILABLE,
                null,
                "v1",
                true);
    }

    @Test
    void claimableForGuestAndBuyer() {
        when(api.listClaimable(any(), any()))
                .thenReturn(List.of(new BuyerCouponApi.ClaimableCouponView(
                        9L,
                        "T",
                        CouponType.AMOUNT_OFF,
                        Money.usd("5"),
                        null,
                        null,
                        Money.usd("50"),
                        "Valid",
                        "v1",
                        false)));
        assertThat(controller
                        .claimable(null, new MockHttpServletRequest())
                        .getFirst()
                        .templateId())
                .isEqualTo("9");
        verify(api).listClaimable(null, null);
        controller.claimable("77", buyer());
        verify(api).listClaimable(42L, 77L);
        assertThatThrownBy(() -> controller.claimable("abc", buyer())).isInstanceOf(BizException.class);
    }

    @Test
    void claimRedeemAndMine() {
        when(api.claim(any())).thenReturn(view());
        when(api.redeemCode(any())).thenReturn(view());
        when(api.myCoupons(eq(42L), eq(CouponTab.USED), any())).thenReturn(new PageResult<>(List.of(view()), 1, 1, 20));
        CouponController.BuyerCouponItem item =
                controller.claim(new CouponController.CouponClaimRequest("9", null), "idem-key-1", buyer());
        assertThat(item.percentOff()).isEqualTo("10");
        assertThat(item.expiringSoon()).isTrue();
        ArgumentCaptor<BuyerCouponApi.ClaimCommand> claim = ArgumentCaptor.forClass(BuyerCouponApi.ClaimCommand.class);
        verify(api).claim(claim.capture());
        assertThat(claim.getValue().requestId()).isEqualTo("idem-key-1");
        assertThat(claim.getValue().client().deviceId()).isEqualTo("dev-1");
        assertThatThrownBy(() -> controller.claim(new CouponController.CouponClaimRequest("9", null), null, buyer()))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.claim(
                        new CouponController.CouponClaimRequest("9", "r"), null, new MockHttpServletRequest()))
                .isInstanceOf(BizException.class);

        controller.redeem(new CouponController.CouponRedeemRequest("save10", "r1", null), null, buyer());
        verify(api).redeemCode(any());
        assertThatThrownBy(() ->
                        controller.redeem(new CouponController.CouponRedeemRequest(" ", "r1", null), null, buyer()))
                .isInstanceOf(BizException.class);

        assertThat(controller.mine("USED", 1, 100, buyer()).items()).hasSize(1);
        assertThatThrownBy(() -> controller.mine("NOPE", 1, 20, buyer())).isInstanceOf(BizException.class);
    }

    @Test
    void tags() {
        when(api.promotionTags(List.of(1L, 2L)))
                .thenReturn(Map.of(
                        1L,
                        List.of(new BuyerCouponApi.PromotionTagView(
                                5L, PromotionType.ORDER_THRESHOLD, "Save $5 on $50+", List.of(), "v1"))));
        Map<String, List<CouponController.PromotionTagItem>> out = controller.tags("1, 2,");
        assertThat(out.get("1").getFirst().text()).isEqualTo("Save $5 on $50+");
        assertThatThrownBy(() -> controller.tags("x")).isInstanceOf(BizException.class);
    }

    // ------------------------------------------------------------ 券详情（cn-#56）

    @Test
    void detailIsTheListItemPlusScopeAndQualifyingItemsPath() {
        when(api.couponDetail(42L, 3L))
                .thenReturn(java.util.Optional.of(new BuyerCouponApi.CouponDetailView(
                        view(),
                        new BuyerCouponApi.ScopeSummary(
                                false,
                                Set.of(10L),
                                Set.of(),
                                Set.of(301L, 30L),
                                Set.of(31L),
                                Set.of("PHYSICAL"),
                                false))));

        var d = controller.detail("3", buyer());

        assertThat(d.couponId()).isEqualTo("3");
        assertThat(d.templateId()).isEqualTo("9");
        assertThat(d.status()).isEqualTo("AVAILABLE");
        assertThat(d.scopeText()).isEqualTo("Sitewide");
        assertThat(d.scope().allItems()).isFalse();
        assertThat(d.scope().categoryIds()).containsExactly("10");
        assertThat(d.scope().productIds()).containsExactly("30", "301");
        assertThat(d.scope().excludeProductIds()).containsExactly("31");
        assertThat(d.scope().fulfillmentTypes()).containsExactly("PHYSICAL");
        assertThat(d.qualifyingItemsPath()).isEqualTo("/search?coupon=9");
    }

    @Test
    void detailOfAnotherBuyersOrUnknownCouponIsNotFound() {
        when(api.couponDetail(42L, 4L)).thenReturn(java.util.Optional.empty());
        for (String id : List.of("4", "abc")) {
            assertThatThrownBy(() -> controller.detail(id, buyer()))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.errorCode()).isEqualTo(com.yuanyuan.common.CommonError.COMMON_NOT_FOUND));
        }
    }
}
