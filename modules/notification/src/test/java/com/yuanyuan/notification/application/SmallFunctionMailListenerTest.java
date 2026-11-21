package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.product.ProductSubmissionReviewed;
import com.yuanyuan.events.promotion.CouponExpiring;
import com.yuanyuan.events.user.UserRegistered;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 变更 iteration-5 #484–#487 的分支：映射停用、收件人缺失、运营邮箱未配置、幂等键。真实 SMTP 见 app NotificationMailpitIntegrationTest。 */
class SmallFunctionMailListenerTest {

    final EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    final NotificationSendApi sender = mock(NotificationSendApi.class);
    final RecipientResolver recipients = mock(RecipientResolver.class);
    final RecipientResolver.Recipient buyer = new RecipientResolver.Recipient(7L, "a@example.test", null, "en-US");

    private NotificationSendApi.SendNowCommand sent() {
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(c.capture());
        return c.getValue();
    }

    private WelcomeMailListener welcome() {
        return new WelcomeMailListener(mappings, sender, recipients, "https://www.x.test");
    }

    private static UserRegistered registered() {
        return new UserRegistered("e1", "U7", Instant.now(), 7L, "GOOGLE", false, null);
    }

    @Test
    void welcomeIsOncePerUserAndHasNoPromoVariable() {
        when(mappings.templates("UserRegistered", "BUYER")).thenReturn(List.of("WELCOME"));
        when(recipients.resolve(7L)).thenReturn(Optional.of(buyer));
        welcome().on(registered());
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("WELCOME:7");
        assertThat(c.variables()).containsOnlyKeys("accountUrl", "helpUrl");
    }

    @Test
    void welcomeSkippedWhenMappingOffOrNoRecipient() {
        when(mappings.templates("UserRegistered", "BUYER")).thenReturn(List.of());
        welcome().on(registered());
        when(mappings.templates("UserRegistered", "BUYER")).thenReturn(List.of("WELCOME"));
        when(recipients.resolve(7L)).thenReturn(Optional.empty());
        welcome().on(registered());
        when(recipients.resolve(7L)).thenReturn(Optional.of(new RecipientResolver.Recipient(7L, null, null, "en-US")));
        welcome().on(registered());
        verify(sender, never()).sendForEvent(any());
    }

    private CouponMailListener coupons() {
        return new CouponMailListener(mappings, sender, recipients, "https://www.x.test");
    }

    private static CouponExpiring expiring(String name) {
        return new CouponExpiring(
                "e1", "C1", Instant.now(), 9L, 7L, name, Instant.parse("2026-11-08T12:00:00Z"), null, null);
    }

    @Test
    void couponNoticeUsesItsOwnRequestIdAndLosAngelesDate() {
        when(mappings.templates("CouponExpiring", "BUYER")).thenReturn(List.of("COUPON_NOTICE"));
        when(recipients.resolve(7L)).thenReturn(Optional.of(buyer));
        coupons().on(expiring(" "));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("COUPON_NOTICE:9");
        assertThat(c.templateCode()).isEqualTo("COUPON_NOTICE");
        assertThat(c.variables()).containsEntry("couponName", "Your coupon");
        assertThat(c.variables().get("couponsUrl")).endsWith("/account/coupons");
    }

    @Test
    void couponNoticeSkippedWhenMappingOffOrNoRecipient() {
        when(mappings.templates("CouponExpiring", "BUYER")).thenReturn(List.of());
        coupons().on(expiring("X"));
        when(mappings.templates("CouponExpiring", "BUYER")).thenReturn(List.of("COUPON_NOTICE"));
        when(recipients.resolve(7L)).thenReturn(Optional.empty());
        coupons().on(expiring("X"));
        verify(sender, never()).sendForEvent(any());
    }

    private static RefundFailed failed(boolean permanent) {
        return new RefundFailed(
                "e9",
                "AS1",
                Instant.now(),
                "RF1",
                "AFTERSALE",
                "PAY1",
                null,
                Money.usd(BigDecimal.TEN),
                null,
                permanent,
                "self.vsmall.2c");
    }

    @Test
    void refundFailedGoesToOpsPerEvent() {
        when(mappings.templates("RefundFailed", "OPS")).thenReturn(List.of("REFUND_FAILED"));
        new RefundFailedMailListener(mappings, sender, "ops@example.test", "https://admin.x.test").on(failed(true));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("REFUND_FAILED:e9");
        assertThat(c.variables().get("nextStep")).contains("offline");
        assertThat(c.variables()).containsEntry("parentOrderNo", "").containsEntry("failCode", "");
        // UAT E24：失败退款在“支付与退款 · 运营”的退款单列表处理（不是退款异常页），链接直接筛到这张退款单
        assertThat(c.variables())
                .containsEntry("adminUrl", "https://admin.x.test/payment/ops?status=FAILED&keyword=RF1");
    }

    @Test
    void refundFailedSkippedWithoutOpsEmailOrMapping() {
        when(mappings.templates("RefundFailed", "OPS")).thenReturn(List.of("REFUND_FAILED"));
        new RefundFailedMailListener(mappings, sender, " ", "https://admin.x.test").on(failed(false));
        new RefundFailedMailListener(mappings, sender, null, "https://admin.x.test").on(failed(false));
        when(mappings.templates("RefundFailed", "OPS")).thenReturn(List.of());
        new RefundFailedMailListener(mappings, sender, "ops@example.test", "https://admin.x.test").on(failed(false));
        verify(sender, never()).sendForEvent(any());
    }

    private ListingMailListener listing(String ops) {
        return new ListingMailListener(mappings, sender, ops, "https://admin.x.test");
    }

    private static ProductSubmissionReviewed reviewed(boolean approved, Long taskId) {
        return new ProductSubmissionReviewed("e1", "5", Instant.now(), 5L, 1L, approved, 11L, taskId, null);
    }

    @Test
    void submissionReviewedFromListingProtocolGoesToOps() {
        when(mappings.templates("ProductSubmissionReviewed", "OPS")).thenReturn(List.of("SUBMISSION_REVIEWED"));
        listing("ops@example.test").on(reviewed(false, 3L));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("SUBMISSION_REVIEWED:5");
        assertThat(c.variables()).containsEntry("result", "rejected").containsEntry("listingTaskId", "3");
    }

    @Test
    void submissionReviewedApprovedWording() {
        when(mappings.templates("ProductSubmissionReviewed", "OPS")).thenReturn(List.of("SUBMISSION_REVIEWED"));
        listing("ops@example.test").on(reviewed(true, 3L));
        assertThat(sent().variables()).containsEntry("result", "approved");
    }

    @Test
    void submissionsCreatedInTheConsoleAndMissingConfigSendNothing() {
        when(mappings.templates("ProductSubmissionReviewed", "OPS")).thenReturn(List.of("SUBMISSION_REVIEWED"));
        listing("ops@example.test").on(reviewed(true, null));
        listing(" ").on(reviewed(true, 3L));
        when(mappings.templates("ProductSubmissionReviewed", "OPS")).thenReturn(List.of());
        listing("ops@example.test").on(reviewed(true, 3L));
        verify(sender, never()).sendForEvent(any());
    }
}
