package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.PaymentMethodType;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper.CustomerRow;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper.SavedRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 已保存的支付方式（切片 P A28，变更 iteration-4 #366）：归属校验、保存与去重、过期不列、删除先在渠道解除。 */
class SavedMethodServiceTest {

    final SavedMethodMapper rows = mock(SavedMethodMapper.class);
    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    final PayTokens tokens = mock(PayTokens.class);
    SavedMethodService service;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(10);
        PaySupport s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC),
                e -> {},
                mock(ChannelEventMapper.class),
                tm);
        service = new SavedMethodService(s, rows, orders, channels, tokens);
        when(tokens.identity(anyString())).thenAnswer(inv -> "id:" + inv.getArgument(0));
    }

    static SavedRow saved(long id, long user, String status, Integer expYear, Integer expMonth) {
        SavedRow r = new SavedRow();
        r.id = id;
        r.payerType = "BUYER";
        r.userId = user;
        r.provider = "stripe";
        r.channelCustomerId = "cus_1";
        r.channelPmId = "pm_" + id;
        r.method = "CARD";
        r.brand = "visa";
        r.last4 = "4242";
        r.expYear = expYear;
        r.expMonth = expMonth;
        r.fingerprint = "id:fp" + id;
        r.status = status;
        r.isDefault = false;
        r.subscriptionInUse = 0;
        return r;
    }

    @Test
    void usingASavedCardRequiresOwnershipAndAnUnexpiredCard() {
        when(rows.find(1L)).thenReturn(saved(1L, 42L, "ACTIVE", 2030, 12));
        var setup = service.setupFor("stripe", 42L, 1L, false);
        assertThat(setup.channelPaymentMethodId()).isEqualTo("pm_1");
        assertThat(setup.channelCustomerId()).isEqualTo("cus_1");
        assertThat(setup.setupFutureUsage()).isNull();
        assertThatThrownBy(() -> service.setupFor("stripe", 7L, 1L, false))
                .hasFieldOrPropertyWithValue("code", "PAY_METHOD_NOT_FOUND");
        when(rows.find(2L)).thenReturn(saved(2L, 42L, "ACTIVE", 2026, 10));
        assertThatThrownBy(() -> service.setupFor("stripe", 42L, 2L, false))
                .hasFieldOrPropertyWithValue("code", "PAY_METHOD_NOT_FOUND");
        when(rows.find(3L)).thenReturn(saved(3L, 42L, "DETACHED", 2030, 1));
        assertThatThrownBy(() -> service.setupFor("stripe", 42L, 3L, false))
                .hasFieldOrPropertyWithValue("code", "PAY_METHOD_NOT_FOUND");
    }

    @Test
    void savingCreatesTheCustomerOnceWithoutPersonalData() {
        CustomerRow c = new CustomerRow();
        c.channelCustomerId = "cus_new";
        when(rows.findCustomer("BUYER", 42L, "stripe")).thenReturn(null, c);
        when(channels.ensureCustomer("stripe", "BUYER:42")).thenReturn("cus_new");
        var setup = service.setupFor("stripe", 42L, null, true);
        assertThat(setup.setupFutureUsage()).isEqualTo("ON_SESSION");
        assertThat(setup.channelCustomerId()).isEqualTo("cus_new");
        verify(rows).insertCustomerIgnore(any());
        assertThat(service.setupFor("stripe", 42L, null, false).channelCustomerId())
                .isNull();
    }

    @Test
    void savedFromPaymentReplacesTheSameCardAndKeepsDefault() {
        PayOrderRow o = new PayOrderRow();
        o.payerType = "BUYER";
        o.userId = 42L;
        when(orders.findByPayNo("PAY1")).thenReturn(o);
        SavedRow old = saved(5L, 42L, "ACTIVE", 2027, 1);
        old.fingerprint = "id:fpX";
        old.isDefault = true;
        when(rows.active("BUYER", 42L)).thenReturn(List.of(old));
        PayTransactionRow t = new PayTransactionRow();
        t.txnNo = "TXN1";
        t.payNo = "PAY1";
        t.provider = "stripe";
        t.setupFutureUsage = "ON_SESSION";
        t.channelCustomerId = "cus_1";
        ChannelPaymentQueryResult q = new ChannelPaymentQueryResult(
                "pi_1",
                ChannelStatus.SUCCEEDED,
                Money.usd("10.00"),
                Money.usd("10.00"),
                "ch_1",
                null,
                null,
                null,
                new PaymentMethodPreview("pm_new", PaymentMethodType.CARD, "fpX", "visa", "4242", 12, 2031, "US"),
                null,
                "cus_1");

        service.saveFromPayment(t, q);

        ArgumentCaptor<SavedRow> row = ArgumentCaptor.forClass(SavedRow.class);
        verify(rows).insertIgnore(row.capture());
        assertThat(row.getValue().channelPmId).isEqualTo("pm_new");
        assertThat(row.getValue().fingerprint).isEqualTo("id:fpX");
        assertThat(row.getValue().isDefault).isTrue();
        assertThat(row.getValue().expYear).isEqualTo(2031);
        verify(rows).detach(eq(5L), any());
        verify(channels).detachPaymentMethod("stripe", "pm_5");
    }

    @Test
    void listHidesExpiredAndDeleteDetachesInTheChannelFirst() {
        when(rows.active("BUYER", 42L))
                .thenReturn(List.of(saved(1L, 42L, "ACTIVE", 2030, 1), saved(2L, 42L, "ACTIVE", 2025, 12)));
        assertThat(service.listSavedMethods(42L)).extracting(v -> v.id()).containsExactly(1L);

        SavedRow r = saved(1L, 42L, "ACTIVE", 2030, 1);
        when(rows.find(1L)).thenReturn(r);
        service.deleteSavedMethod(42L, 1L);
        verify(channels).detachPaymentMethod("stripe", "pm_1");
        verify(rows).detach(eq(1L), any());

        assertThatThrownBy(() -> service.deleteSavedMethod(7L, 1L))
                .hasFieldOrPropertyWithValue("code", "PAY_METHOD_NOT_FOUND");
        r.subscriptionInUse = 1;
        assertThatThrownBy(() -> service.deleteSavedMethod(42L, 1L))
                .hasFieldOrPropertyWithValue("code", "PAY_METHOD_IN_USE");
    }

    @Test
    void channelFailureKeepsTheCard() {
        SavedRow r = saved(1L, 42L, "ACTIVE", 2030, 1);
        when(rows.find(1L)).thenReturn(r);
        doThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE))
                .when(channels)
                .detachPaymentMethod(anyString(), anyString());
        assertThatThrownBy(() -> service.deleteSavedMethod(42L, 1L))
                .hasFieldOrPropertyWithValue("code", "PAY_CHANNEL_UNAVAILABLE");
        verify(rows, never()).detach(anyLong(), any());
    }
}
