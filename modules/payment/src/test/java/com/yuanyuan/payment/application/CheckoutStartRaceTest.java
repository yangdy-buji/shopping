package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
import com.yuanyuan.payment.api.CloseOutcome;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 关单与发起支付并发（变更 iteration-5 #840）：新建尝试在支付单行锁内复查（已关闭、别的请求新建的进行中尝试），绑定渠道单时尝试已被取消则撤单；
 * 关单只取消仍未绑定渠道单的尝试。夹具与 {@link WechatCheckoutTest} 相同（内存表），用微信支付扫码走一遍发起支付。
 */
class CheckoutStartRaceTest {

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
    PaySupport s;
    PaymentResultProcessor results;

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
        s = new PaySupport(ids::incrementAndGet, clock, e -> {}, mock(ChannelEventMapper.class), tm);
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
        results = new PaymentResultProcessor(
                s, orders, txns, mock(RefundEngine.class), redis, mock(PostPaymentService.class));
        service = new CheckoutPaymentService(
                s,
                orders,
                txns,
                channels,
                results,
                tokens,
                redis,
                mock(SavedMethodService.class),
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

    /** 第 n 次（从 1 起）对支付单加行锁时执行 action：ensureOrder 是第 1 次，新建尝试是第 2 次。 */
    private void onLock(int n, Runnable action) {
        AtomicInteger calls = new AtomicInteger();
        when(orders.lockByPayNo(anyString())).thenAnswer(a -> {
            if (calls.incrementAndGet() == n) {
                action.run();
            }
            return orderRows.get(a.<String>getArgument(0));
        });
    }

    private PayOrderRow order() {
        return orderRows.values().iterator().next();
    }

    @Test
    void anOrderClosedBeforeTheAttemptIsInsertedIsNotChargedAndNoChannelPaymentIsCreated() {
        onLock(2, () -> order().status = "CLOSED");
        assertThatThrownBy(() -> service.start(cmd("P1", null, "web")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_ORDER_CLOSED.code());
        assertThat(txnRows).isEmpty();
        verify(channels, never()).createPayment(any());
    }

    @Test
    void anAttemptStartedByAnotherRequestAfterTheLockExpiredStopsThisOne() {
        onLock(2, () -> {
            PayTransactionRow other = new PayTransactionRow();
            other.id = 9L;
            other.txnNo = "TXN-OTHER";
            other.payNo = order().payNo;
            other.status = "CREATED";
            other.amount = new BigDecimal("12.30");
            txnRows.put(other.txnNo, other);
        });
        assertThatThrownBy(() -> service.start(cmd("P2", null, "web")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_IN_PROGRESS.code());
        assertThat(txnRows).containsOnlyKeys("TXN-OTHER");
        verify(channels, never()).createPayment(any());
    }

    @Test
    void anAttemptCanceledWhileTheChannelPaymentWasBeingCreatedIsAbandonedAndNotReturned() {
        org.mockito.Mockito.doAnswer(a -> {
                    // 关单在建渠道单期间取消了这笔尝试并关了支付单
                    txnRows.get(a.<String>getArgument(0)).status = "CANCELED";
                    order().status = "CLOSED";
                    return 0;
                })
                .when(txns)
                .bindChannelPayment(anyString(), anyString(), any(), any(), any());
        assertThatThrownBy(() -> service.start(cmd("P3", null, "web")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_ORDER_CLOSED.code());
        verify(channels).cancelPayment(eq("wechatpay"), anyString());
        verify(txns).recordAbandonedChannelPayment(anyString(), anyString(), any());
    }

    @Test
    void anAbandonedChannelPaymentStaysFindableEvenWhenCancelingItFails() {
        // 别的请求取消了这笔尝试（支付单仍待支付），而渠道撤单失败（如建单即已扣款）：渠道单号仍记到尝试上，回调能找到并自动退款
        org.mockito.Mockito.doAnswer(a -> {
                    txnRows.get(a.<String>getArgument(0)).status = "CANCELED";
                    return 0;
                })
                .when(txns)
                .bindChannelPayment(anyString(), anyString(), any(), any(), any());
        when(txns.recordAbandonedChannelPayment(anyString(), anyString(), any()))
                .thenAnswer(a -> {
                    txnRows.get(a.<String>getArgument(0)).channelPaymentId = a.getArgument(1);
                    return 1;
                });
        org.mockito.Mockito.doThrow(
                        new BizException(com.yuanyuan.channel.payment.api.ChannelPaymentError.CHANNEL_PAYMENT_STATE))
                .when(channels)
                .cancelPayment(anyString(), anyString());
        assertThatThrownBy(() -> service.start(cmd("P6", null, "web")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_IN_PROGRESS.code());
        PayTransactionRow t = txnRows.values().iterator().next();
        assertThat(t.status).isEqualTo("CANCELED");
        assertThat(t.channelPaymentId).isNotNull();
        verify(channels).cancelPayment(eq("wechatpay"), eq(t.channelPaymentId));
    }

    @Test
    void anOrderPaidBeforeTheAttemptIsInsertedIsReportedAsAlreadyPaid() {
        onLock(2, () -> order().status = "PAID");
        assertThatThrownBy(() -> service.start(cmd("P7", null, "web")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_ALREADY_PAID.code());
        assertThat(txnRows).isEmpty();
    }

    @Test
    void anAttemptThatSucceededMeanwhileIsReportedAsAlreadyPaid() {
        onLock(2, () -> {
            PayTransactionRow other = new PayTransactionRow();
            other.id = 9L;
            other.txnNo = "TXN-PAID";
            other.payNo = order().payNo;
            other.status = "SUCCEEDED";
            other.amount = new BigDecimal("12.30");
            txnRows.put(other.txnNo, other);
        });
        assertThatThrownBy(() -> service.start(cmd("P8", null, "web")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_ALREADY_PAID.code());
        verify(channels, never()).createPayment(any());
    }

    @Test
    void closingSkipsAnAttemptThatWasBoundToAChannelPaymentInTheMeantime() {
        PayOrderRow o = new PayOrderRow();
        o.id = 1L;
        o.payNo = "PAY1";
        o.parentOrderNo = "P4";
        o.status = "WAIT_PAY";
        o.amount = new BigDecimal("12.30");
        o.currency = "CNY";
        o.expireAt = LocalDateTime.ofInstant(NOW.plus(Duration.ofHours(1)), ZoneOffset.UTC);
        orderRows.put(o.payNo, o);
        PayTransactionRow t = new PayTransactionRow();
        t.id = 2L;
        t.txnNo = "TXN1";
        t.payNo = "PAY1";
        t.provider = "wechatpay";
        t.status = "CREATED";
        txnRows.put(t.txnNo, t);
        // 关单列出尝试时还没绑定；取消前发起支付刚绑定了渠道单
        when(txns.markCanceledIfUnbound(eq("TXN1"), any())).thenAnswer(a -> {
            t.channelPaymentId = "wx-prepay-1";
            return 0;
        });
        PayCloseService close = new PayCloseService(s, orders, txns, channels, results);
        PayTransactionRow listed = new PayTransactionRow();
        listed.id = 2L;
        listed.txnNo = "TXN1";
        listed.payNo = "PAY1";
        listed.provider = "wechatpay";
        listed.status = "CREATED";
        when(txns.listByPayNo("PAY1")).thenReturn(java.util.List.of(listed));
        assertThat(close.tryClose("P4", "PAY_TIMEOUT")).isEqualTo(CloseOutcome.PAYING);
        assertThat(t.status).isEqualTo("CREATED");
        verify(orders, never()).markClosed(anyLong(), any(Integer.class), any(), any());
    }

    @Test
    void closingCancelsAnAttemptThatNeverGotAChannelPayment() {
        PayOrderRow o = new PayOrderRow();
        o.id = 1L;
        o.payNo = "PAY2";
        o.parentOrderNo = "P5";
        o.status = "WAIT_PAY";
        o.version = 0;
        orderRows.put(o.payNo, o);
        PayTransactionRow t = new PayTransactionRow();
        t.id = 3L;
        t.txnNo = "TXN2";
        t.payNo = "PAY2";
        t.status = "CREATED";
        txnRows.put(t.txnNo, t);
        when(txns.markCanceledIfUnbound(eq("TXN2"), any())).thenAnswer(a -> {
            t.status = "CANCELED";
            return 1;
        });
        when(orders.markClosed(anyLong(), any(Integer.class), any(), any())).thenReturn(1);
        PayCloseService close = new PayCloseService(s, orders, txns, channels, results);
        assertThat(close.tryClose("P5", "PAY_TIMEOUT")).isEqualTo(CloseOutcome.CLOSABLE);
        verify(orders).markClosed(eq(1L), eq(0), eq("PAY_TIMEOUT"), any());
    }

    @Test
    void theLockTtlFallsBackToTheDefaultWhenUnsetOrNotPositive() {
        assertThat(CheckoutPaymentService.DEFAULT_LOCK_TTL).isEqualTo(Duration.ofMinutes(2));
        assertThat(lockTtlUsed(null, "P9")).isEqualTo(Duration.ofMinutes(2));
        assertThat(lockTtlUsed(Duration.ZERO, "P10")).isEqualTo(Duration.ofMinutes(2));
        assertThat(lockTtlUsed(Duration.ofSeconds(45), "P11")).isEqualTo(Duration.ofSeconds(45));
    }

    private Duration lockTtlUsed(Duration configured, String parent) {
        PayRedis redis = mock(PayRedis.class);
        when(redis.tryLock(anyString(), any(Duration.class))).thenReturn("lock");
        CheckoutPaymentService svc = new CheckoutPaymentService(
                s,
                orders,
                txns,
                channels,
                results,
                new PayTokens(mockProvider(signer), mock(ObjectProvider.class), mockProvider(identityCipher())),
                redis,
                mock(SavedMethodService.class),
                router,
                new PaymentAttempts(orders, txns, channels, results),
                mock(SplitPayments.class),
                configured);
        svc.start(cmd(parent, null, "web"));
        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(redis, org.mockito.Mockito.atLeastOnce()).tryLock(anyString(), ttl.capture());
        return ttl.getValue();
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> mockProvider(T value) {
        ObjectProvider<T> p = mock(ObjectProvider.class);
        when(p.getObject()).thenReturn(value);
        return p;
    }

    private static SecretCipher identityCipher() {
        return new SecretCipher() {
            @Override
            public byte[] encrypt(byte[] plaintext) {
                return plaintext;
            }

            @Override
            public byte[] decrypt(byte[] ciphertext) {
                return ciphertext;
            }
        };
    }
}
