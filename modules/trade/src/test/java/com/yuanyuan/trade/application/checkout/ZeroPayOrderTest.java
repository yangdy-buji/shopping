package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.payment.api.PayOrderStatus;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 零元单（变更 iteration-5 #781）：应付为 0 不走支付渠道（不 startPayment / prepare / confirm、不按卡限购、不调营销按支付方式复核），
 * 按账号风控后经 settleWithoutCharge 结算并返回 SUCCEEDED；风控拦截返回 FAILED 不结算；每账号每业务日上限按 sys_config。
 */
class ZeroPayOrderTest {

    static final Instant NOW = Instant.parse("2026-11-14T20:00:00Z"); // 洛杉矶 11-14 12:00
    final PaymentApi payment = mock(PaymentApi.class);
    final RiskApi risk = mock(RiskApi.class);
    final PromotionCalcApi promotion = mock(PromotionCalcApi.class);
    final PurchaseLimitService limits = mock(PurchaseLimitService.class);
    final TradeSqlMapper sql = mock(TradeSqlMapper.class);
    final OrderLines orders = mock(OrderLines.class);
    final SysConfig config = mock(SysConfig.class);
    final com.yuanyuan.trade.application.order.OrderBizCodeService bizCodes =
            mock(com.yuanyuan.trade.application.order.OrderBizCodeService.class);
    CheckoutPayments service;
    CheckoutApplicationService submitter;
    SubmitResultQuery results;
    final com.yuanyuan.user.api.InviteOnlyApi inviteOnly = mock(com.yuanyuan.user.api.InviteOnlyApi.class);

    /** 邀约内测（cn-#108）：没受邀的账号提交时被拒，不读会话、不落单。 */
    @Test
    void uninvitedAccountsCannotSubmit() {
        when(orders.parentByToken("tok")).thenReturn(null);
        CheckoutApi.SubmitOrderCommand cmd = mock(CheckoutApi.SubmitOrderCommand.class);
        when(cmd.submitToken()).thenReturn("tok");
        when(cmd.userId()).thenReturn(7L);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> submitter.submit(cmd, () -> {
                    throw new AssertionError("session must not be read");
                }))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("TRADE_INVITE_ONLY"));
    }

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(1);
        CheckoutStore store = mock(CheckoutStore.class);
        OrderLines orderLines = orders;
        TradeSqlMapper tradeSql = sql;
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
                bizCodes,
                new CheckoutPaymentRisk(orderLines, tradeSql, risk, promotion, limits, signer, template, clock));
        results = new SubmitResultQuery(store, orderLines, tradeSql, payment, clock, service);
        submitter = new CheckoutApplicationService(
                store,
                mock(CheckoutCalculator.class),
                mock(OrderPlacementService.class),
                orderLines,
                tradeSql,
                risk,
                ids::incrementAndGet,
                e -> {},
                template,
                clock,
                mock(com.yuanyuan.config.api.ExtDefinitionQueryApi.class),
                mock(com.yuanyuan.spi.runtime.ext.ExtensionExecutor.class),
                config,
                service,
                results,
                inviteOnly);
        when(risk.challengeConfig()).thenReturn(new RiskApi.ChallengeConfig(null, null));
        when(config.getInt(eq(CheckoutApplicationService.ZERO_PAY_DAILY_LIMIT), anyInt()))
                .thenAnswer(a -> a.getArgument(1));
    }

    private static CheckoutPayments.PayRequest request(String amount, boolean withCard) {
        return new CheckoutPayments.PayRequest(
                "P1",
                List.of("O1"),
                Money.usd(amount),
                NOW.plusSeconds(900),
                7L,
                withCard ? new CheckoutApi.PaymentMethodConfirmation("CARD", "ctoken_x", null, false) : null,
                null,
                "P1:tok",
                "1.2.3.4",
                "sess",
                "dev");
    }

    private void riskVerdict(RiskApi.RiskVerdict v) {
        when(risk.assess(any())).thenReturn(new RiskApi.RiskAssessment(v, List.of(), 0, null, null));
    }

    /** 平台 SPI A4（platform-spi #16）：零元结算与渠道发起都带父单业务身份，支付单建单时写入。 */
    @Test
    void bothPaymentPathsCarryTheParentBizCode() {
        riskVerdict(RiskApi.RiskVerdict.ALLOW);
        when(bizCodes.parentBizCode("P1")).thenReturn("voucher.self.vsmall.2c");
        when(payment.settleWithoutCharge(any()))
                .thenReturn(new PaymentApi.PaymentStartView(
                        "PAY1", "TXN1", "internal", Money.usd("0.00"), NOW, false, null, List.of()));
        when(payment.startPayment(any()))
                .thenThrow(new com.yuanyuan.common.BizException(
                        com.yuanyuan.payment.api.PaymentError.PAY_AMOUNT_BELOW_CARD_MINIMUM));

        service.pay(request("0.00", false));
        CheckoutApi.SubmitOrderView card = service.pay(request("0.30", true));

        ArgumentCaptor<PaymentApi.SettleZeroCommand> zero = ArgumentCaptor.forClass(PaymentApi.SettleZeroCommand.class);
        verify(payment).settleWithoutCharge(zero.capture());
        assertThat(zero.getValue().bizCode()).isEqualTo("voucher.self.vsmall.2c");
        ArgumentCaptor<PaymentApi.StartPaymentCommand> start =
                ArgumentCaptor.forClass(PaymentApi.StartPaymentCommand.class);
        verify(payment).startPayment(start.capture());
        assertThat(start.getValue().bizCode()).isEqualTo("voucher.self.vsmall.2c");
        assertThat(card.paymentStatus()).isEqualTo("FAILED");
    }

    @Test
    void zeroOrderSettlesWithoutChannelAndSucceeds() {
        riskVerdict(RiskApi.RiskVerdict.ALLOW);
        when(payment.settleWithoutCharge(any()))
                .thenReturn(new PaymentApi.PaymentStartView(
                        "PAY1", "TXN1", "internal", Money.usd("0.00"), NOW, false, null, List.of()));

        // 前端即使带了卡也按服务端金额走零元分支
        CheckoutApi.SubmitOrderView v = service.pay(request("0.00", true));

        assertThat(v.paymentStatus()).isEqualTo("SUCCEEDED");
        assertThat(v.payNo()).isEqualTo("PAY1");
        assertThat(v.failReason()).isNull();
        ArgumentCaptor<PaymentApi.SettleZeroCommand> cmd = ArgumentCaptor.forClass(PaymentApi.SettleZeroCommand.class);
        verify(payment).settleWithoutCharge(cmd.capture());
        assertThat(cmd.getValue().payableToken().amount().isZero()).isTrue();
        assertThat(cmd.getValue().requestId()).isEqualTo("P1:tok");
        verify(payment, never()).startPayment(any());
        verify(payment, never()).preparePaymentMethod(any());
        verify(payment, never()).confirmPayment(any());
        verify(limits, never()).checkCard(anyString(), any());
        verify(promotion, never()).checkIdentityOnPay(anyString(), any());
        verify(sql).setPayNo(eq("P1"), eq("PAY1"), any());
        ArgumentCaptor<RiskApi.RiskAssessRequest> assess = ArgumentCaptor.forClass(RiskApi.RiskAssessRequest.class);
        verify(risk).assess(assess.capture());
        assertThat(assess.getValue().scene()).isEqualTo(RiskApi.RiskScene.CONFIRM_PAYMENT);
        assertThat(assess.getValue().attributes()).isEmpty();
    }

    @Test
    void riskBlockedZeroOrderIsNotSettled() {
        riskVerdict(RiskApi.RiskVerdict.BLOCK);

        CheckoutApi.SubmitOrderView v = service.pay(request("0.00", false));

        assertThat(v.paymentStatus()).isEqualTo("FAILED");
        assertThat(v.failReason()).isEqualTo(UserError.RISK_BLOCKED.name());
        verify(payment, never()).settleWithoutCharge(any());
    }

    @Test
    void challengeWithoutVerifiedCaptchaIsNotSettled() {
        riskVerdict(RiskApi.RiskVerdict.CHALLENGE);

        CheckoutApi.SubmitOrderView v = service.pay(request("0.00", false));

        assertThat(v.paymentStatus()).isEqualTo("FAILED");
        assertThat(v.failReason()).isEqualTo(UserError.RISK_CHALLENGE_REQUIRED.name());
        verify(payment, never()).settleWithoutCharge(any());
    }

    @Test
    void positiveAmountWithoutMethodStillRequiresPaymentMethod() {
        CheckoutApi.SubmitOrderView v = service.pay(request("1.00", false));

        assertThat(v.paymentStatus()).isEqualTo("FAILED");
        assertThat(v.failReason()).isEqualTo("PAYMENT_METHOD_REQUIRED");
        verify(payment, never()).settleWithoutCharge(any());
    }

    @Test
    void dailyLimitCountsSinceStartOfLosAngelesBusinessDay() {
        when(sql.countZeroPayOrdersSince(eq(7L), any())).thenReturn(2);
        assertThat(submitter.zeroPayLimitReached(7L)).isFalse();
        when(sql.countZeroPayOrdersSince(eq(7L), any())).thenReturn(3);
        assertThat(submitter.zeroPayLimitReached(7L)).isTrue();
        ArgumentCaptor<LocalDateTime> since = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(sql, org.mockito.Mockito.atLeastOnce()).countZeroPayOrdersSince(eq(7L), since.capture());
        // 洛杉矶 11-14 00:00（PST）= UTC 08:00
        assertThat(since.getValue()).isEqualTo(LocalDateTime.of(2026, 11, 14, 8, 0));
    }

    @Test
    void dailyLimitZeroOrNegativeMeansUnlimited() {
        when(config.getInt(eq(CheckoutApplicationService.ZERO_PAY_DAILY_LIMIT), anyInt()))
                .thenReturn(0);
        when(sql.countZeroPayOrdersSince(anyLong(), any())).thenReturn(100);
        assertThat(submitter.zeroPayLimitReached(7L)).isFalse();
    }

    @Test
    void replayOfPaidZeroOrderIsSuccess() {
        ParentOrderRow p = new ParentOrderRow();
        p.parentOrderNo = "P1";
        p.userId = 7L;
        p.totalPayAmount = BigDecimal.ZERO;
        p.payDeadline = LocalDateTime.ofInstant(NOW.plusSeconds(900), ZoneOffset.UTC);
        p.payStatus = "UNPAID"; // 支付已成功、订单推进（OrderPaymentListener 异步）尚未完成
        p.payNo = "PAY1";
        when(orders.ordersOf("P1")).thenReturn(List.of());
        when(payment.queryByParentOrder("P1"))
                .thenReturn(new PaymentApi.PayOrderView(
                        "PAY1",
                        "P1",
                        PayOrderStatus.PAID,
                        Money.usd("0.00"),
                        Money.usd("0.00"),
                        Money.usd("0.00"),
                        "TXN1",
                        NOW,
                        NOW.plusSeconds(900),
                        List.of()));

        assertThat(results.replay(p).paymentStatus()).isEqualTo("SUCCEEDED");
        p.payStatus = "PAID";
        assertThat(results.replay(p).paymentStatus()).isEqualTo("SUCCEEDED");
    }
}
