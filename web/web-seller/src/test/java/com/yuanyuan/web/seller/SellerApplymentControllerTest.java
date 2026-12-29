package com.yuanyuan.web.seller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerDisclosure;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.payment.api.SellerApplymentApi;
import com.yuanyuan.payment.api.SellerApplymentApi.SellerApplymentForm;
import com.yuanyuan.payment.api.SellerApplymentApi.SellerApplymentView;
import com.yuanyuan.payment.api.SellerPayoutApi;
import com.yuanyuan.payment.api.SellerPayoutApi.SellerPayoutAccount;
import com.yuanyuan.web.seller.SellerApplymentController.SellerApplymentRequest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

/** 开通微信支付收款的接口（iteration-5 #1072）：只给入驻商家用；执照取审核通过的资料，商家不能另填。 */
class SellerApplymentControllerTest {

    final SellerApplymentApi applyments = mock(SellerApplymentApi.class);
    final SellerOnboardingApi onboarding = mock(SellerOnboardingApi.class);
    final MerchantApi merchants = mock(MerchantApi.class);
    final SellerAudit audit = mock(SellerAudit.class);
    final SellerPayoutApi payouts = mock(SellerPayoutApi.class);
    final SellerApplymentController controller =
            new SellerApplymentController(applyments, onboarding, merchants, audit, "https://shop.test");
    final SellerPayoutController payout = new SellerPayoutController(
            payouts, mock(SellerAccountApi.class), audit, applyments, merchants, "https://seller.test");
    final MockHttpServletRequest http = new MockHttpServletRequest();

    @BeforeEach
    void setUp() {
        http.setAttribute(
                SellerSessions.CURRENT, new StaffSession(5L, 9L, "茶杯铺", "ACTIVE", "店长", SellerRole.OWNER, Set.of(), 0));
        when(applyments.available()).thenReturn(true);
        when(payouts.available()).thenReturn(true);
        mode(CooperationMode.MARKETPLACE);
        when(onboarding.disclosure(9L))
                .thenReturn(Optional.of(
                        new SellerDisclosure("茶杯铺", "杭州茶杯有限公司", "杭州", false, "1", "a@b.test", "91330110MA00000000")));
    }

    private void mode(CooperationMode m) {
        when(merchants.getSeller(9L)).thenReturn(new MerchantApi.SellerView(9L, "茶杯铺", "THIRD_PARTY", "ACTIVE", m));
    }

    private static SellerApplymentView view(String status) {
        return new SellerApplymentView(
                "AP1", "wechatpay-ecommerce", status, "6789", null, List.of(), Instant.EPOCH, Instant.EPOCH);
    }

    @Test
    void theLicenseComesFromTheApprovedProfile() {
        when(applyments.submitApplyment(eq(9L), eq(5L), any())).thenReturn(view("REVIEWING"));
        SellerApplymentRequest r = new SellerApplymentRequest(
                true,
                "茶杯",
                "m1",
                "杭州市",
                "2020-01-01",
                null,
                "张三",
                "33010019900101123X",
                "m2",
                "m3",
                "2020-01-01",
                "2040-01-01",
                true,
                "招商银行",
                "支行",
                "杭州茶杯有限公司",
                "123456789",
                "13800001234");

        assertThat(controller.submit(r, http).status()).isEqualTo("REVIEWING");

        ArgumentCaptor<SellerApplymentForm> f = ArgumentCaptor.forClass(SellerApplymentForm.class);
        verify(applyments).submitApplyment(eq(9L), eq(5L), f.capture());
        assertThat(f.getValue().licenseNumber()).isEqualTo("91330110MA00000000");
        assertThat(f.getValue().licenseName()).isEqualTo("杭州茶杯有限公司");
        assertThat(f.getValue().licenseTo()).isEqualTo("长期");
        assertThat(f.getValue().idTo()).isEqualTo("2040-01-01");
        assertThat(f.getValue().storeUrl()).isEqualTo("https://shop.test");
        verify(audit).record(eq(http), eq("seller:applyment:submit"), any(), eq("9"), any());
        assertThat(r.toString()).doesNotContain("张三");
    }

    @Test
    void progressIsShownBeforeAndAfterSubmitting() {
        assertThat(controller.current(http).status()).isEqualTo("NONE");
        assertThat(controller.current(http).banks()).contains("招商银行");
        assertThat(payout.account(http).status()).isEqualTo("NONE");

        when(applyments.refreshApplyment(9L)).thenReturn(Optional.of(view("REJECTED")));
        assertThat(controller.current(http).accountTail()).isEqualTo("6789");
        when(payouts.account(9L))
                .thenReturn(Optional.of(new SellerPayoutAccount(9L, "p", "", "ONBOARDING", List.of(), Instant.EPOCH)));
        assertThat(payout.account(http))
                .isEqualTo(new SellerPayoutController.SellerPayoutAccountJson(true, "ONBOARDING", true));

        when(applyments.uploadImage(any())).thenReturn("m9");
        assertThat(controller
                        .upload(new SellerApplymentController.ApplymentImageRequest(new byte[] {1}), http)
                        .imageId())
                .isEqualTo("m9");
    }

    @Test
    void consignmentSellersArePaidOfflineAndDoNotApply() {
        mode(CooperationMode.CONSIGNMENT);
        assertThatThrownBy(() -> controller.current(http)).isInstanceOf(BizException.class);
        assertThat(payout.account(http).available()).isFalse();
    }
}
