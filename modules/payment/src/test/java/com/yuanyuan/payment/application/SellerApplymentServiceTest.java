package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ApplymentView;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.api.SellerApplymentApi.SellerApplymentForm;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.SellerApplymentMapper;
import com.yuanyuan.payment.infrastructure.SellerApplymentRow;
import com.yuanyuan.payment.infrastructure.SellerPayoutMapper;
import com.yuanyuan.payment.infrastructure.SellerPayoutRows.AccountRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 商家开户申请（iteration-5 #1072）：资料检查、重复提交、渠道拒收与失败、开通后写收款账户。 */
class SellerApplymentServiceTest {

    private static final String P = "wechatpay-ecommerce";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 29, 10, 0);

    final SellerApplymentMapper rows = mock(SellerApplymentMapper.class);
    final SellerPayoutMapper accounts = mock(SellerPayoutMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    SellerApplymentService service;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenAnswer(i -> new SimpleTransactionStatus());
        PaySupport s = new PaySupport(
                () -> 1L,
                Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC),
                e -> {},
                mock(ChannelEventMapper.class),
                tm);
        service = new SellerApplymentService(rows, accounts, channels, s, () -> 77L, P);
        when(channels.supportsSellerApplyment(P)).thenReturn(true);
        when(rows.insert(any())).thenReturn(1);
        when(rows.resubmit(any())).thenReturn(1);
        when(rows.record(anyLong(), anyInt(), anyString(), any(), anyString(), any()))
                .thenReturn(1);
    }

    private static SellerApplymentRow row(String status, int version) {
        SellerApplymentRow r = new SellerApplymentRow();
        r.sellerId = 9L;
        r.applymentNo = "AP77";
        r.provider = P;
        r.status = status;
        r.accountTail = "6789";
        r.notes = "a\nb";
        r.submittedAt = NOW.minusHours(1);
        r.checkedAt = NOW.minusHours(1);
        r.version = version;
        return r;
    }

    private static SellerApplymentForm form(String licenseTo, String idNumber, boolean corporate, String bank) {
        return new SellerApplymentForm(
                true,
                "茶杯铺",
                "m1",
                "91330110MA00000000",
                "杭州茶杯有限公司",
                "杭州市余杭区",
                "2020-01-01",
                licenseTo,
                "张三",
                idNumber,
                "m2",
                "m3",
                "2020-01-01",
                "2040-01-01",
                corporate,
                bank,
                "招商银行杭州支行",
                "杭州茶杯有限公司",
                "123456789",
                "13800001234",
                "茶杯铺",
                "https://shop.test");
    }

    private static SellerApplymentForm valid() {
        return form("长期", "33010019900101123X", true, "招商银行");
    }

    private static void code(String code, Object field, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.details().get("field")).isEqualTo(field);
        });
    }

    @Test
    void detailsThatWechatPayWouldRefuseAreCaughtFirst() {
        Map<String, SellerApplymentForm> bad = Map.of(
                "licenseTo", form("2019-01-01", "33010019900101123X", true, "招商银行"),
                "idNumber", form("长期", "330100", true, "招商银行"),
                "corporateAccount", form("长期", "33010019900101123X", false, "招商银行"),
                "bank", form("长期", "33010019900101123X", true, "某某银行"));
        bad.forEach(
                (field, f) -> code("PAY_SELLER_APPLYMENT_INVALID", field, () -> service.submitApplyment(9L, 5L, f)));
        code(
                "PAY_SELLER_APPLYMENT_INVALID",
                "licenseTo",
                () -> service.submitApplyment(9L, 5L, form("not-a-date", "33010019900101123X", true, "招商银行")));
        verify(rows, never()).insert(any());
        assertThat(valid().toString()).doesNotContain("张三", "123456789");
    }

    @Test
    void theFirstSubmissionKeepsOnlyTheAccountTail() {
        when(rows.find(9L)).thenReturn(null, row("REVIEWING", 1));
        when(channels.submitApplyment(any())).thenReturn(new ApplymentView("REVIEWING", null, null, List.of()));

        assertThat(service.submitApplyment(9L, 5L, valid()).status()).isEqualTo("REVIEWING");

        ArgumentCaptor<SellerApplymentRow> saved = ArgumentCaptor.forClass(SellerApplymentRow.class);
        verify(rows).insert(saved.capture());
        assertThat(saved.getValue().applymentNo).isEqualTo("AP77");
        assertThat(saved.getValue().accountTail).isEqualTo("6789");
        verify(rows).record(eq(9L), eq(0), eq("REVIEWING"), eq(null), eq(""), eq(NOW));
        verify(accounts, never()).saveAccount(any());
    }

    @Test
    void aRejectedApplicationIsResubmittedUnderTheSameNumber() {
        when(rows.find(9L)).thenReturn(row("REJECTED", 4));
        when(channels.submitApplyment(any())).thenReturn(new ApplymentView("REVIEWING", null, null, List.of()));

        service.submitApplyment(9L, 5L, valid());

        ArgumentCaptor<ChannelPaymentApi.ApplymentCommand> sent =
                ArgumentCaptor.forClass(ChannelPaymentApi.ApplymentCommand.class);
        verify(channels).submitApplyment(sent.capture());
        assertThat(sent.getValue().applymentNo()).isEqualTo("AP77");
        verify(rows).record(eq(9L), eq(5), eq("REVIEWING"), any(), anyString(), any());
    }

    @Test
    void anApplicationBeingProcessedIsNotSentAgain() {
        SellerApplymentRow justSent = row("SUBMITTING", 0);
        justSent.submittedAt = NOW.minusSeconds(5);
        when(rows.find(9L)).thenReturn(justSent);
        code("PAY_SELLER_APPLYMENT_IN_PROGRESS", null, () -> service.submitApplyment(9L, 5L, valid()));

        when(rows.find(9L)).thenReturn(row("REVIEWING", 1));
        when(rows.resubmit(any())).thenReturn(0);
        code("PAY_SELLER_APPLYMENT_IN_PROGRESS", null, () -> service.submitApplyment(9L, 5L, valid()));
        verify(channels, never()).submitApplyment(any());
    }

    @Test
    void refusalsAndOutagesAreToldApart() {
        when(channels.submitApplyment(any()))
                .thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_STATE))
                .thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE));
        code("PAY_SELLER_APPLYMENT_INVALID", null, () -> service.submitApplyment(9L, 5L, valid()));
        code("CHANNEL_PAYMENT_UNAVAILABLE", null, () -> service.submitApplyment(9L, 5L, valid()));
        verify(rows, never()).record(anyLong(), anyInt(), anyString(), any(), anyString(), any());
    }

    @Test
    void anApprovedSellerCanReceiveMoneyAndAFrozenOneCannot() {
        when(rows.find(9L)).thenReturn(row("NEED_SIGN", 2));
        when(channels.queryApplyment(P, "AP77")).thenReturn(new ApplymentView("ACTIVE", "1900990909", null, List.of()));
        service.refreshApplyment(9L);
        ArgumentCaptor<AccountRow> saved = ArgumentCaptor.forClass(AccountRow.class);
        verify(accounts).saveAccount(saved.capture());
        assertThat(saved.getValue().channelAccountId).isEqualTo("1900990909");
        assertThat(saved.getValue().status).isEqualTo("ACTIVE");

        AccountRow existing = saved.getValue();
        when(accounts.account(9L)).thenReturn(existing);
        when(channels.queryApplyment(P, "AP77")).thenReturn(new ApplymentView("DISABLED", null, null, List.of()));
        service.refreshApplyment(9L);
        assertThat(existing.status).isEqualTo("DISABLED");
    }

    @Test
    void aFailedCheckIsPutOffAndLeavesTheStateAlone() {
        when(rows.open(NOW.minusMinutes(9))).thenReturn(List.of(row("SUBMITTING", 1)));
        when(channels.queryApplyment(P, "AP77"))
                .thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID));
        service.refreshOpen();
        verify(rows).checked(9L, NOW);
        verify(rows, never()).record(anyLong(), anyInt(), anyString(), any(), anyString(), any());

        when(rows.find(9L)).thenReturn(row("REJECTED", 1));
        assertThat(service.refreshApplyment(9L).orElseThrow().notes()).containsExactly("a", "b");
    }

    @Test
    void onlyJpgAndPngWithinTheLimitArePassedOn() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0, 0, 0, 0};
        byte[] jpg = {(byte) 0xFF, (byte) 0xD8, 0, 0, 0, 0, 0, 0};
        when(channels.uploadApplymentImage(P, "image.png", png)).thenReturn("m-png");
        when(channels.uploadApplymentImage(P, "image.jpg", jpg)).thenReturn("m-jpg");
        assertThat(service.uploadImage(png)).isEqualTo("m-png");
        assertThat(service.uploadImage(jpg)).isEqualTo("m-jpg");
        code("PAY_SELLER_APPLYMENT_INVALID", "image", () -> service.uploadImage("%PDF-1.7".getBytes()));
        code("PAY_SELLER_APPLYMENT_INVALID", "image", () -> service.uploadImage(null));

        when(channels.supportsSellerApplyment(P)).thenReturn(false);
        code("PAY_SELLER_PAYOUT_UNAVAILABLE", null, () -> service.uploadImage(png));
    }
}
