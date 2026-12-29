package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.PayerType;
import com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayRedis;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 收银台接入微信支付（中国站 C3-1c，cn-#31；公众号 JSAPI cn-#68）：只请求 WECHAT_PAY、有 openid 才带给渠道（JSAPI）、
 * 小程序与手机微信内置浏览器缺 openid 拒绝、小程序与公众号的调起参数互不复用、
 * 同额同动作且 prepay 仍有效的尝试复用（不再建单），超过 110 分钟或换了动作类型重建。支付单与尝试用内存表。
 */
class WechatCheckoutTest {

    static final Instant NOW = Instant.parse("2026-12-03T02:00:00Z");
    static final Currency CNY = Currency.getInstance("CNY");
    final PayTokenSigner signer = PayTokenSigner.fromHmacKey("k".repeat(32).getBytes(StandardCharsets.UTF_8));
    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    final ChannelRouter router = mock(ChannelRouter.class);
    final Map<String, PayOrderRow> orderRows = new LinkedHashMap<>();
    final Map<String, PayTransactionRow> txnRows = new LinkedHashMap<>();
    final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    CheckoutPaymentService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(100);
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        PaySupport s = new PaySupport(ids::incrementAndGet, clock, e -> {}, mock(ChannelEventMapper.class), tm);
        ObjectProvider<PayTokenSigner> signers = mock(ObjectProvider.class);
        when(signers.getObject()).thenReturn(signer);
        ObjectProvider<SecretCipher> ciphers = mock(ObjectProvider.class);
        when(ciphers.getObject()).thenReturn(new SecretCipher() {
            @Override
            public byte[] encrypt(byte[] plaintext) {
                return plaintext;
            }

            @Override
            public byte[] decrypt(byte[] ciphertext) {
                return ciphertext;
            }
        });
        PayTokens tokens = new PayTokens(signers, mock(ObjectProvider.class), ciphers);
        PayRedis redis = mock(PayRedis.class);
        when(redis.tryLock(anyString(), any(Duration.class))).thenReturn("lock");
        PaymentResultProcessor results = new PaymentResultProcessor(
                s, orders, txns, mock(RefundEngine.class), redis, mock(PostPaymentService.class));
        service = new CheckoutPaymentService(
                s,
                orders,
                txns,
                channels,
                results,
                tokens,
                redis,
                mock(
                        SavedMethodService.class,
                        call -> call.getMethod().getReturnType() == SavedMethodService.Setup.class
                                ? SavedMethodService.Setup.NONE
                                : RETURNS_DEFAULTS.answer(call)),
                router,
                new PaymentAttempts(orders, txns, channels, results),
                mock(SplitPayments.class));
        when(router.route(eq(PaymentMethodType.WECHAT_PAY), any(), anyLong())).thenReturn("wechatpay");
        fakeTables();
    }

    private void fakeTables() {
        when(orders.insertIgnore(any())).thenAnswer(a -> {
            PayOrderRow r = a.getArgument(0);
            if (orderRows.values().stream().anyMatch(o -> o.parentOrderNo.equals(r.parentOrderNo))) {
                return 0;
            }
            r.version = 0;
            orderRows.put(r.payNo, r);
            return 1;
        });
        when(orders.findByParent(anyString()))
                .thenAnswer(a -> orderRows.values().stream()
                        .filter(o -> o.parentOrderNo.equals(a.getArgument(0)))
                        .findFirst()
                        .orElse(null));
        when(orders.findByPayNo(anyString())).thenAnswer(a -> orderRows.get(a.<String>getArgument(0)));
        when(orders.lockByPayNo(anyString())).thenAnswer(a -> orderRows.get(a.<String>getArgument(0)));
        when(txns.insert(any(PayTransactionRow.class))).thenAnswer(a -> {
            PayTransactionRow t = a.getArgument(0);
            txnRows.put(t.txnNo, t);
            return 1;
        });
        when(txns.listByPayNo(anyString()))
                .thenAnswer(a -> txnRows.values().stream()
                        .filter(t -> t.payNo.equals(a.getArgument(0)))
                        .toList());
        when(txns.findByTxnNo(anyString())).thenAnswer(a -> txnRows.get(a.<String>getArgument(0)));
        when(txns.bindChannelPayment(anyString(), anyString(), any(), any(), any()))
                .thenAnswer(a -> {
                    PayTransactionRow t = txnRows.get(a.<String>getArgument(0));
                    t.channelPaymentId = a.getArgument(1);
                    t.frontActionType = a.getArgument(2);
                    t.clientSecretEnc = a.getArgument(3);
                    return 1;
                });
        when(txns.markCanceled(anyLong(), any(Integer.class), any())).thenAnswer(a -> {
            txnRows.values().stream()
                    .filter(t -> t.id == (long) a.getArgument(0))
                    .forEach(t -> t.status = "CANCELED");
            return 1;
        });
        when(channels.createPayment(any())).thenAnswer(a -> {
            ChannelCreatePaymentCommand c = a.getArgument(0);
            if ("h5".equals(c.clientType())) {
                return new ChannelPaymentResult(
                        c.txnNo(),
                        ChannelStatus.REQUIRES_PAYMENT_METHOD,
                        new ChannelPaymentApi.FrontAction(
                                ChannelPaymentApi.FrontAction.Type.REDIRECT_URL,
                                "https://wx.tenpay.com/h5?no=" + c.txnNo()),
                        null,
                        null);
            }
            return c.payerOpenId() == null
                    ? new ChannelPaymentResult(
                            c.txnNo(),
                            ChannelStatus.REQUIRES_PAYMENT_METHOD,
                            new ChannelPaymentApi.FrontAction(
                                    ChannelPaymentApi.FrontAction.Type.QR_CODE,
                                    "weixin://wxpay/bizpayurl?pr=" + c.txnNo()),
                            null,
                            null)
                    : new ChannelPaymentResult(
                            c.txnNo(),
                            ChannelStatus.REQUIRES_PAYMENT_METHOD,
                            new ChannelPaymentApi.FrontAction(
                                    ChannelPaymentApi.FrontAction.Type.WECHAT_JSAPI, "{\"package\":\"prepay_id=wx1\"}"),
                            null,
                            null);
        });
    }

    private PayableToken token(String parent) {
        return signer.signed(new PayableToken(
                parent,
                PayerType.BUYER,
                7L,
                Money.of("12.30", CNY),
                "NORMAL",
                NOW.plus(Duration.ofHours(4)),
                now.get(),
                null));
    }

    private StartPaymentCommand cmd(String parent, String openid, String client) {
        return new StartPaymentCommand(
                "req-" + parent,
                token(parent),
                PaymentMethodType.WECHAT_PAY,
                null,
                false,
                "1.2.3.4",
                "sess",
                "vsshop.2c",
                openid,
                client,
                null);
    }

    private ChannelCreatePaymentCommand lastCreate(int times) {
        ArgumentCaptor<ChannelCreatePaymentCommand> c = ArgumentCaptor.forClass(ChannelCreatePaymentCommand.class);
        verify(channels, times(times)).createPayment(c.capture());
        return c.getValue();
    }

    @Test
    void webClientGetsQrCodeAndOnlyWechatPayIsRequested() {
        var v = service.start(cmd("P1", null, "web"));

        assertThat(v.provider()).isEqualTo("wechatpay");
        assertThat(v.serverConfirmation()).isTrue();
        assertThat(v.frontAction().type()).isEqualTo("QR_CODE");
        assertThat(v.frontAction().value()).startsWith("weixin://wxpay/bizpayurl");
        ChannelCreatePaymentCommand c = lastCreate(1);
        assertThat(c.allowedMethods()).isEqualTo(Set.of(com.yuanyuan.channel.payment.api.PaymentMethodType.WECHAT_PAY));
        assertThat(c.payerOpenId()).isNull();
        assertThat(c.clientType()).isEqualTo("web");
        assertThat(c.amount()).isEqualTo(Money.of("12.30", CNY));
        PayTransactionRow t = txnRows.get(v.txnNo());
        assertThat(t.method).isEqualTo("WECHAT_PAY");
        assertThat(t.frontActionType).isEqualTo("QR_CODE");
    }

    /** cn-#128、cn-#133：商品描述给微信与支付宝；Stripe 会当账单后缀，不传。 */
    @Test
    void goodsDescriptionGoesToWechatAndAlipayOnly() {
        service.start(described("P21", PaymentMethodType.WECHAT_PAY));
        assertThat(lastCreate(1).statementDescriptor()).isEqualTo("保温杯 ×1");

        when(router.route(eq(PaymentMethodType.ALIPAY), any(), anyLong())).thenReturn("alipay");
        service.start(described("P22", PaymentMethodType.ALIPAY));
        assertThat(lastCreate(2).statementDescriptor()).isEqualTo("保温杯 ×1");

        when(router.route(eq(PaymentMethodType.CARD), any(), anyLong())).thenReturn("stripe");
        service.start(described("P23", PaymentMethodType.CARD));
        assertThat(lastCreate(3).statementDescriptor()).isNull();
    }

    private StartPaymentCommand described(String parent, PaymentMethodType method) {
        return new StartPaymentCommand(
                "req-" + parent,
                token(parent),
                method,
                null,
                false,
                "1.2.3.4",
                "sess",
                "vsshop.2c",
                null,
                "web",
                "保温杯 ×1");
    }

    @Test
    void miniprogramWithOpenidGetsJsapiParams() {
        var v = service.start(cmd("P2", "oPAYER", "miniprogram"));

        assertThat(v.frontAction().type()).isEqualTo("WECHAT_JSAPI");
        ChannelCreatePaymentCommand c = lastCreate(1);
        assertThat(c.payerOpenId()).isEqualTo("oPAYER");
        assertThat(c.toString()).doesNotContain("oPAYER");
        assertThat(cmd("P2", "oPAYER", "miniprogram").toString()).doesNotContain("oPAYER");
    }

    @Test
    void miniprogramWithoutOpenidIsRejectedBeforeRouting() {
        assertThatThrownBy(() -> service.start(cmd("P3", " ", "miniprogram")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_WECHAT_PAYER_REQUIRED.code());
        verifyNoInteractions(channels, router);
        assertThat(orderRows).isEmpty();
    }

    @Test
    void wechatBrowserOnPhonePaysWithOfficialAccountJsapiAndRecordsTheClient() {
        var v = service.start(cmd("P7", "oOA", "wechat-h5"));

        assertThat(v.frontAction().type()).isEqualTo("WECHAT_JSAPI");
        ChannelCreatePaymentCommand c = lastCreate(1);
        assertThat(c.payerOpenId()).isEqualTo("oOA");
        assertThat(c.clientType()).isEqualTo("wechat-h5");
        assertThat(txnRows.get(v.txnNo()).clientType).isEqualTo("wechat-h5");
    }

    @Test
    void wechatBrowserOnPhoneWithoutOpenidIsRejectedBeforeRouting() {
        assertThatThrownBy(() -> service.start(cmd("P8", null, "wechat-h5")))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_WECHAT_PAYER_REQUIRED.code());
        verifyNoInteractions(channels, router);
    }

    @Test
    void jsapiParamsAreNotReusedAcrossMiniProgramAndOfficialAccount() {
        var mini = service.start(cmd("P9", "oPAYER", "miniprogram"));
        var oa = service.start(cmd("P9", "oOA", "wechat-h5"));
        assertThat(oa.txnNo()).isNotEqualTo(mini.txnNo());
        assertThat(txnRows.get(mini.txnNo()).status).isEqualTo("CANCELED");
        var oaAgain = service.start(cmd("P9", "oOA", "wechat-h5"));
        assertThat(oaAgain.txnNo()).isEqualTo(oa.txnNo());
        lastCreate(2);
    }

    @Test
    void mobileBrowserIsRejectedUntilH5PayIsEnabled() {
        when(channels.clientConfig("wechatpay")).thenReturn(Map.of("appId", "wx1"));
        assertThatThrownBy(() -> service.start(cmd("P10", null, "h5")))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_CAPABILITY_UNSUPPORTED.code());
        verify(channels, times(0)).createPayment(any());
        assertThat(orderRows).isEmpty();
    }

    @Test
    void mobileBrowserRedirectsToWechatAndEveryTryGetsAFreshLink() {
        when(channels.clientConfig("wechatpay")).thenReturn(Map.of(PaymentMethodType.WECHAT_H5_ENABLED, "true"));
        var first = service.start(cmd("P11", null, "h5"));

        assertThat(first.frontAction().type()).isEqualTo("REDIRECT_URL");
        assertThat(first.frontAction().value()).startsWith("https://wx.tenpay.com/");
        ChannelCreatePaymentCommand c = lastCreate(1);
        assertThat(c.payerOpenId()).isNull();
        assertThat(c.clientType()).isEqualTo("h5");
        assertThat(c.payerClientIp()).isEqualTo("1.2.3.4");
        assertThat(c.toString()).doesNotContain("1.2.3.4");
        // 链接只有 5 分钟有效：不留存、不复用，再点一次先取消旧尝试再建新单
        assertThat(txnRows.get(first.txnNo()).clientSecretEnc).isNull();
        var again = service.start(cmd("P11", null, "h5"));
        assertThat(again.txnNo()).isNotEqualTo(first.txnNo());
        assertThat(txnRows.get(first.txnNo()).status).isEqualTo("CANCELED");
        lastCreate(2);
    }

    @Test
    void savedMethodsAreNotSupportedForWechatPay() {
        StartPaymentCommand save = new StartPaymentCommand(
                "req",
                token("P4"),
                PaymentMethodType.WECHAT_PAY,
                null,
                true,
                "1.2.3.4",
                "sess",
                "vsshop.2c",
                null,
                null,
                null);
        assertThatThrownBy(() -> service.start(save))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_CAPABILITY_UNSUPPORTED.code());
    }

    @Test
    void sameActionWithinPrepayLifetimeIsReused() {
        var first = service.start(cmd("P5", null, "web"));
        now.set(NOW.plus(Duration.ofMinutes(100)));
        var again = service.start(cmd("P5", null, "web"));

        assertThat(again.txnNo()).isEqualTo(first.txnNo());
        assertThat(again.frontAction()).isEqualTo(first.frontAction());
        lastCreate(1);
    }

    @Test
    void expiredPrepayOrDifferentActionIsRecreated() {
        var first = service.start(cmd("P6", null, "web"));
        now.set(NOW.plus(Duration.ofMinutes(111)));
        var later = service.start(cmd("P6", null, "web"));
        assertThat(later.txnNo()).isNotEqualTo(first.txnNo());
        assertThat(txnRows.get(first.txnNo()).status).isEqualTo("CANCELED");

        var jsapi = service.start(cmd("P6", "oPAYER", "miniprogram"));
        assertThat(jsapi.txnNo()).isNotEqualTo(later.txnNo());
        assertThat(jsapi.frontAction().type()).isEqualTo("WECHAT_JSAPI");
        lastCreate(3);
    }

    @Test
    void reuseRuleChecksStatusAmountActionAndAge() {
        PayTransactionRow t = new PayTransactionRow();
        t.provider = "wechatpay";
        t.status = "CREATED";
        t.channelPaymentId = "TXN1";
        t.clientSecretEnc = "x";
        t.frontActionType = "QR_CODE";
        t.amount = new BigDecimal("12.30");
        t.createdAt = LocalDateTime.ofInstant(NOW.minus(Duration.ofMinutes(109)), ZoneOffset.UTC);
        BigDecimal amount = new BigDecimal("12.30");

        assertThat(service.wechatReusable(t, amount, "QR_CODE")).isTrue();
        assertThat(service.wechatReusable(t, amount, "WECHAT_JSAPI")).isFalse();
        assertThat(service.wechatReusable(t, new BigDecimal("12.31"), "QR_CODE"))
                .isFalse();
        t.status = "FAILED";
        assertThat(service.wechatReusable(t, amount, "QR_CODE")).isFalse();
        t.status = "CREATED";
        t.createdAt = LocalDateTime.ofInstant(NOW.minus(Duration.ofMinutes(111)), ZoneOffset.UTC);
        assertThat(service.wechatReusable(t, amount, "QR_CODE")).isFalse();
    }
}
