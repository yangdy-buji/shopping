package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.order.OrderBizCodeService;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 转给支付的人机验证令牌只能是校验过的（变更 iteration-5 #848）：人机验证未启用时不转交任何令牌，
 * 支付失败计数要求验证时交易停在 prepare，不再风控与确认。
 */
class CardPayCaptchaTest {

    static final Instant NOW = Instant.parse("2026-12-08T04:00:00Z");
    final PaymentApi payment = mock(PaymentApi.class);
    final RiskApi risk = mock(RiskApi.class);
    final SysConfig config = mock(SysConfig.class);
    CheckoutPayments service;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        CheckoutStore store = mock(CheckoutStore.class);
        OrderLines orderLines = mock(OrderLines.class);
        TradeSqlMapper tradeSql = mock(TradeSqlMapper.class);
        PayTokenSigner signer = PayTokenSigner.fromHmacKey("t".repeat(32).getBytes(StandardCharsets.UTF_8));
        TransactionTemplate template = new TransactionTemplate(tm);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new CheckoutPayments(
                store,
                tradeSql,
                payment,
                risk,
                signer,
                template,
                clock,
                mock(OrderBizCodeService.class),
                new CheckoutPaymentRisk(
                        orderLines,
                        tradeSql,
                        risk,
                        mock(PromotionCalcApi.class),
                        mock(PurchaseLimitService.class),
                        signer,
                        template,
                        clock),
                orderLines);
        when(config.getInt(eq(CheckoutApplicationService.ZERO_PAY_DAILY_LIMIT), anyInt()))
                .thenAnswer(a -> a.getArgument(1));
        when(payment.startPayment(any()))
                .thenReturn(new PaymentApi.PaymentStartView(
                        "PAY1", "TXN1", "stripe", Money.usd("20.00"), NOW.plusSeconds(900), true, null, List.of()));
    }

    private static CheckoutPayments.PayRequest request(String captcha, boolean verified) {
        return new CheckoutPayments.PayRequest(
                "P1",
                List.of("O1"),
                Money.usd("20.00"),
                NOW.plusSeconds(900),
                7L,
                new CheckoutApi.PaymentMethodConfirmation("CARD", "ctoken_1"),
                captcha,
                "P1:tok",
                "1.2.3.4",
                "sess",
                "dev",
                verified);
    }

    private void turnstile(boolean enabled) {
        when(risk.challengeConfig())
                .thenReturn(
                        enabled
                                ? new RiskApi.ChallengeConfig("TURNSTILE", "site-key")
                                : new RiskApi.ChallengeConfig(null, null));
    }

    @Test
    void withVerificationOffNoTokenIsForwarded() {
        turnstile(false);
        assertThat(service.captchaForPayment(request("anything", false))).isNull();
        verify(risk, never()).verifyChallenge(anyString(), anyString(), anyString());
    }

    @Test
    void withVerificationOnOnlyAPassingTokenIsForwarded() {
        turnstile(true);
        when(risk.verifyChallenge("PAY:P1", "good", "1.2.3.4")).thenReturn(true);
        when(risk.verifyChallenge("PAY:P1", "bad", "1.2.3.4")).thenReturn(false);
        assertThat(service.captchaForPayment(request("good", false))).isEqualTo("good");
        assertThat(service.captchaForPayment(request("bad", false))).isNull();
        assertThat(service.captchaForPayment(request(" ", false))).isNull();
    }

    @Test
    void aTokenVerifiedAtSubmitIsForwardedWithoutASecondCheck() {
        turnstile(false);
        assertThat(service.captchaForPayment(request("checked", true))).isEqualTo("checked");
        verify(risk, never()).verifyChallenge(anyString(), anyString(), anyString());
    }

    @Test
    void captchaRequiredByPaymentStopsBeforeRiskAndConfirm() {
        turnstile(false);
        when(payment.preparePaymentMethod(any()))
                .thenReturn(new PaymentApi.PaymentMethodPreviewView("TXN1", null, null, null, true));

        CheckoutApi.SubmitOrderView v = service.pay(request("anything", false));

        assertThat(v.paymentStatus()).isEqualTo("FAILED");
        assertThat(v.failReason()).isEqualTo(UserError.RISK_CHALLENGE_REQUIRED.name());
        assertThat(v.payNo()).isEqualTo("PAY1");
        ArgumentCaptor<PaymentApi.PreparePaymentMethodCommand> prepare =
                ArgumentCaptor.forClass(PaymentApi.PreparePaymentMethodCommand.class);
        verify(payment).preparePaymentMethod(prepare.capture());
        assertThat(prepare.getValue().captchaToken()).isNull();
        verify(risk, never()).assess(any());
        verify(payment, never()).confirmPayment(any());
    }
}
