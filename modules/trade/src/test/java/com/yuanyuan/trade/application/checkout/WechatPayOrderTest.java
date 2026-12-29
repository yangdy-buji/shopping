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
 * 微信支付（中国站 C3-1c，cn-#31）：没有服务端确认，start 前按账号风控（BLOCK / 未过的 CHALLENGE 不发起），不 prepare / confirm、
 * 不按卡限购；付款人 openid 与发起端原样交给支付；返回 REQUIRES_ACTION 与下一步动作（类型 + 值）。methodOf 只加微信 / 支付宝，
 * Apple Pay / Google Pay 仍按 CARD。
 */
class WechatPayOrderTest {

    static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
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

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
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
                new CheckoutPaymentRisk(orderLines, tradeSql, risk, promotion, limits, signer, template, clock),
                orderLines);
        when(risk.challengeConfig()).thenReturn(new RiskApi.ChallengeConfig(null, null));
        when(config.getInt(eq(CheckoutApplicationService.ZERO_PAY_DAILY_LIMIT), anyInt()))
                .thenAnswer(a -> a.getArgument(1));
    }

    static final java.util.Currency CNY = java.util.Currency.getInstance("CNY");

    private static CheckoutPayments.PayRequest request(String openid, String client) {
        return new CheckoutPayments.PayRequest(
                "P1",
                List.of("O1"),
                Money.of("88.00", CNY),
                NOW.plusSeconds(1800),
                7L,
                new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", null, null, false, openid, client),
                null,
                "P1:tok",
                "1.2.3.4",
                "sess",
                "dev");
    }

    private void riskVerdict(RiskApi.RiskVerdict v) {
        when(risk.assess(any())).thenReturn(new RiskApi.RiskAssessment(v, List.of(), 0, null, null));
    }

    private void started(String type, String value) {
        when(payment.startPayment(any()))
                .thenReturn(new PaymentApi.PaymentStartView(
                        "PAY1",
                        "TXN1",
                        "wechatpay",
                        Money.of("88.00", CNY),
                        NOW.plusSeconds(1800),
                        true,
                        new PaymentApi.FrontAction(type, value),
                        List.of()));
    }

    @Test
    void wechatPayStartsAfterAccountRiskAndReturnsTheFrontAction() {
        riskVerdict(RiskApi.RiskVerdict.ALLOW);
        when(bizCodes.parentBizCode("P1")).thenReturn("vsshop.2c");
        started("WECHAT_JSAPI", "{\"package\":\"prepay_id=wx1\"}");

        CheckoutApi.SubmitOrderView v = service.pay(request("oPAYER", "miniprogram"));

        assertThat(v.paymentStatus()).isEqualTo("REQUIRES_ACTION");
        assertThat(v.nextActionType()).isEqualTo("WECHAT_JSAPI");
        assertThat(v.nextActionClientSecret()).contains("prepay_id=wx1");
        assertThat(v.payNo()).isEqualTo("PAY1");
        ArgumentCaptor<PaymentApi.StartPaymentCommand> start =
                ArgumentCaptor.forClass(PaymentApi.StartPaymentCommand.class);
        verify(payment).startPayment(start.capture());
        assertThat(start.getValue().method()).isEqualTo(com.yuanyuan.payment.api.PaymentMethodType.WECHAT_PAY);
        assertThat(start.getValue().payerOpenId()).isEqualTo("oPAYER");
        assertThat(start.getValue().clientType()).isEqualTo("miniprogram");
        assertThat(start.getValue().bizCode()).isEqualTo("vsshop.2c");
        assertThat(start.getValue().savedMethodId()).isNull();
        verify(payment, never()).preparePaymentMethod(any());
        verify(payment, never()).confirmPayment(any());
        verify(limits, never()).checkCard(anyString(), any());
        verify(promotion, never()).checkIdentityOnPay(anyString(), any());
        verify(sql).setPayNo(eq("P1"), eq("PAY1"), any());
        ArgumentCaptor<RiskApi.RiskAssessRequest> assess = ArgumentCaptor.forClass(RiskApi.RiskAssessRequest.class);
        verify(risk).assess(assess.capture());
        assertThat(assess.getValue().scene()).isEqualTo(RiskApi.RiskScene.CONFIRM_PAYMENT);
    }

    private static com.yuanyuan.trade.infrastructure.OrderItemRow item(String title) {
        var i = new com.yuanyuan.trade.infrastructure.OrderItemRow();
        i.title = title;
        i.itemType = "GOODS";
        i.quantity = java.math.BigDecimal.ONE;
        return i;
    }

    private String sentDescription(String method) {
        riskVerdict(RiskApi.RiskVerdict.ALLOW);
        started("QR_CODE", "weixin://x");
        CheckoutPayments.PayRequest r = request(null, "web");
        service.pay(new CheckoutPayments.PayRequest(
                r.parentOrderNo(),
                r.orderNos(),
                r.amount(),
                r.payDeadline(),
                r.userId(),
                new CheckoutApi.PaymentMethodConfirmation(method, null, null, false, null, "web"),
                null,
                r.requestId(),
                r.clientIp(),
                r.sessionId(),
                r.deviceId()));
        ArgumentCaptor<PaymentApi.StartPaymentCommand> c =
                ArgumentCaptor.forClass(PaymentApi.StartPaymentCommand.class);
        verify(payment).startPayment(c.capture());
        return c.getValue().goodsDescription();
    }

    /** cn-#128：微信账单与小程序购物订单展示真实商品名。 */
    @Test
    void wechatPayCarriesTheGoodsDescription() {
        when(orders.itemsOf(List.of("O1"))).thenReturn(List.of(item("精选好物礼盒 尝鲜装")));
        assertThat(sentDescription("WECHAT_PAY")).isEqualTo("精选好物礼盒 尝鲜装 ×1");
    }

    @Test
    void alipayCarriesItToo() {
        when(orders.itemsOf(List.of("O1"))).thenReturn(List.of(item("礼盒")));
        assertThat(sentDescription("ALIPAY")).isEqualTo("礼盒 ×1");
    }

    /** 描述只是展示文案：取不到也要能付款。 */
    @Test
    void descriptionFailureDoesNotBlockPayment() {
        when(orders.itemsOf(List.of("O1"))).thenThrow(new IllegalStateException("db"));
        assertThat(sentDescription("WECHAT_PAY")).isNull();
    }

    @Test
    void webGetsQrCode() {
        riskVerdict(RiskApi.RiskVerdict.ALLOW);
        started("QR_CODE", "weixin://wxpay/bizpayurl?pr=abc");

        CheckoutApi.SubmitOrderView v = service.pay(request(null, "web"));

        assertThat(v.paymentStatus()).isEqualTo("REQUIRES_ACTION");
        assertThat(v.nextActionType()).isEqualTo("QR_CODE");
        assertThat(v.nextActionClientSecret()).isEqualTo("weixin://wxpay/bizpayurl?pr=abc");
    }

    @Test
    void riskBlockOrUnverifiedChallengeDoesNotStart() {
        riskVerdict(RiskApi.RiskVerdict.BLOCK);
        CheckoutApi.SubmitOrderView blocked = service.pay(request(null, "web"));
        assertThat(blocked.paymentStatus()).isEqualTo("FAILED");
        assertThat(blocked.failReason()).isEqualTo(UserError.RISK_BLOCKED.name());

        riskVerdict(RiskApi.RiskVerdict.CHALLENGE);
        CheckoutApi.SubmitOrderView challenged = service.pay(request(null, "web"));
        assertThat(challenged.failReason()).isEqualTo(UserError.RISK_CHALLENGE_REQUIRED.name());
        verify(payment, never()).startPayment(any());
    }

    @Test
    void startFailureIsReportedWithItsCode() {
        riskVerdict(RiskApi.RiskVerdict.ALLOW);
        when(payment.startPayment(any()))
                .thenThrow(new com.yuanyuan.common.BizException(
                        com.yuanyuan.payment.api.PaymentError.PAY_WECHAT_PAYER_REQUIRED));

        CheckoutApi.SubmitOrderView v = service.pay(request(null, "miniprogram"));

        assertThat(v.paymentStatus()).isEqualTo("FAILED");
        assertThat(v.failReason()).isEqualTo("PAY_WECHAT_PAYER_REQUIRED");
    }

    @Test
    void methodOfOnlyAddsWechatAndAlipay() {
        assertThat(CheckoutPayments.methodOf("WECHAT_PAY"))
                .isEqualTo(com.yuanyuan.payment.api.PaymentMethodType.WECHAT_PAY);
        assertThat(CheckoutPayments.methodOf("alipay")).isEqualTo(com.yuanyuan.payment.api.PaymentMethodType.ALIPAY);
        assertThat(CheckoutPayments.methodOf("PAYPAL")).isEqualTo(com.yuanyuan.payment.api.PaymentMethodType.PAYPAL);
        for (String wallet : List.of("APPLE_PAY", "GOOGLE_PAY", "CARD")) {
            assertThat(CheckoutPayments.methodOf(wallet)).isEqualTo(com.yuanyuan.payment.api.PaymentMethodType.CARD);
        }
    }

    @Test
    void confirmationKeepsOpenidOutOfToStringAndNeedsNoToken() {
        CheckoutApi.PaymentMethodConfirmation c =
                new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", null, null, false, "oPAYER", "web");
        assertThat(c.present()).isTrue();
        assertThat(c.toString()).doesNotContain("oPAYER");
        assertThat(new CheckoutApi.PaymentMethodConfirmation("CARD", null).present())
                .isFalse();
    }

    /** 父单里有入驻商家的子单：每张子单的应付与平台出资的优惠一起交给支付（iteration-5 #1071）。 */
    @Test
    void marketplaceOrdersCarryEachSellersShare() {
        riskVerdict(RiskApi.RiskVerdict.ALLOW);
        when(bizCodes.parentBizCode("P1")).thenReturn("vsshop.2c");
        com.yuanyuan.trade.infrastructure.TradeOrderRow o = new com.yuanyuan.trade.infrastructure.TradeOrderRow();
        o.orderNo = "O1";
        o.sellerId = 9L;
        o.payAmount = new java.math.BigDecimal("88.00");
        o.cooperationMode = com.yuanyuan.common.model.CooperationMode.MARKETPLACE;
        when(orders.ordersOf("P1")).thenReturn(List.of(o));
        when(orders.detailsOf("O1"))
                .thenReturn(List.of(detail("PLATFORM", "-5.00"), detail("SELLER", "-3.00"), detail(null, "96.00")));
        when(payment.startPayment(any(), any()))
                .thenReturn(new PaymentApi.PaymentStartView(
                        "PAY1",
                        "TXN1",
                        "wechatpay-ecommerce",
                        Money.of("88.00", CNY),
                        NOW.plusSeconds(1800),
                        true,
                        new PaymentApi.FrontAction("QR_CODE", "weixin://x"),
                        List.of()));

        assertThat(service.pay(request(null, "web")).nextActionType()).isEqualTo("QR_CODE");

        verify(payment, never()).startPayment(any());
        ArgumentCaptor<List<PaymentApi.SellerShare>> shares = ArgumentCaptor.captor();
        verify(payment).startPayment(any(), shares.capture());
        assertThat(shares.getValue()).singleElement().satisfies(x -> {
            assertThat(x.orderNo()).isEqualTo("O1");
            assertThat(x.sellerId()).isEqualTo(9L);
            assertThat(x.amount().amount()).isEqualByComparingTo("88.00");
            assertThat(x.platformSubsidy().amount()).isEqualByComparingTo("5.00");
        });
    }

    private static com.yuanyuan.trade.infrastructure.AmountDetailRow detail(String bearer, String amount) {
        com.yuanyuan.trade.infrastructure.AmountDetailRow d = new com.yuanyuan.trade.infrastructure.AmountDetailRow();
        d.bearer = bearer;
        d.amount = new java.math.BigDecimal(amount);
        return d;
    }
}
