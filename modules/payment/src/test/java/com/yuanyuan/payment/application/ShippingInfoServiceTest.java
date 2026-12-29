package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.payment.api.PaymentShippingApi;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PaySplitMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.ShippingUploadMapper;
import com.yuanyuan.payment.infrastructure.ShippingUploadRow;
import com.yuanyuan.user.api.WechatAuthApi;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 发货信息上传（cn-#36）：发送前占住一行，别的路径已占住时不再发；记结果用占住后的版本；公众号内付款不登记（cn-#68）。 */
class ShippingInfoServiceTest {

    private final ShippingUploadMapper uploads = mock(ShippingUploadMapper.class);
    private final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    private final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    private final WechatAuthApi wechat = mock(WechatAuthApi.class);
    private final PaySupport s = mock(PaySupport.class);
    private final PayOrderMapper orders = mock(PayOrderMapper.class);
    private final PaySplitMapper splits = mock(PaySplitMapper.class);
    private final ShippingInfoService service =
            new ShippingInfoService(orders, txns, uploads, channels, wechat, s, splits);
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 3, 2, 0);

    @BeforeEach
    void setUp() {
        when(s.nowUtc()).thenReturn(now);
        when(s.now()).thenReturn(Instant.parse("2026-12-03T02:00:00Z"));
        PayTransactionRow t = new PayTransactionRow();
        t.txnNo = "TXN1";
        t.channelPaymentId = "TXN1";
        when(txns.findByTxnNo("TXN1")).thenReturn(t);
        when(channels.clientConfig("wechatpay")).thenReturn(Map.of("appId", "wxMP"));
        when(wechat.openidOf(7L, "wxMP")).thenReturn(Optional.of("oP"));
        when(channels.uploadShippingInfo(any()))
                .thenReturn(new ChannelPaymentApi.ShippingUploadResult("UPLOADED", null, null));
    }

    private static ShippingUploadRow row(int version) {
        ShippingUploadRow r = new ShippingUploadRow();
        r.txnNo = "TXN1";
        r.parentOrderNo = "P1";
        r.provider = "wechatpay";
        r.userId = 7L;
        r.logisticsType = "EXPRESS";
        r.allDelivered = true;
        r.packagesJson =
                "[{\"trackingNo\":\"SF1\",\"carrierCode\":\"SF\",\"itemDesc\":\"x\",\"receiverContact\":null}]";
        r.status = "PENDING";
        r.attempts = 0;
        r.version = version;
        return r;
    }

    @Test
    void officialAccountJsapiPaymentsAreNotMiniProgramTradesAndAreNotRegistered() {
        PayOrderRow o = new PayOrderRow();
        o.parentOrderNo = "P1";
        o.paidTxnNo = "TXN2";
        o.userId = 7L;
        when(orders.findByParent("P1")).thenReturn(o);
        PayTransactionRow t = new PayTransactionRow();
        t.txnNo = "TXN2";
        t.status = "SUCCEEDED";
        t.provider = "wechatpay";
        t.frontActionType = "WECHAT_JSAPI";
        t.clientType = "wechat-h5";
        when(txns.findByTxnNo("TXN2")).thenReturn(t);

        assertThat(service.requestShippingUpload(
                        new PaymentShippingApi.ShippingUploadRequest("P1", "EXPRESS", List.of())))
                .isEqualTo(PaymentShippingApi.RequestOutcome.NOT_APPLICABLE);
        verify(uploads, never()).insertIgnore(any());
    }

    @Test
    void aRowAlreadyClaimedElsewhereIsNotSentAgain() {
        when(uploads.due(now, 50)).thenReturn(List.of(row(3)));
        when(uploads.claim(eq("TXN1"), eq(3), any(), any())).thenReturn(0);

        service.uploadDue();

        verify(channels, never()).uploadShippingInfo(any());
        verify(uploads, never()).recordAttempt(anyString(), anyInt(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aClaimedRowIsSentOnceAndRecordedWithTheClaimedVersion() {
        when(uploads.due(now, 50)).thenReturn(List.of(row(3)));
        when(uploads.claim("TXN1", 3, now.plus(ShippingInfoService.LEASE), now)).thenReturn(1);
        when(uploads.recordAttempt(anyString(), anyInt(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);

        service.uploadDue();

        verify(channels).uploadShippingInfo(any());
        verify(uploads).recordAttempt("TXN1", 4, "UPLOADED", null, null, null, now, now);
    }

    /** 合单支付（iteration-5 #1072）：包裹归到自己的子单，说明整个父单的每个子单各带一份，每笔子单最多 15 个。 */
    @Test
    void packagesOfCombinedPaymentsAreGroupedBySubOrder() {
        PaymentShippingApi.ShippingPackage whole = new PaymentShippingApi.ShippingPackage(null, null, "次卡*1", null);
        assertThat(ShippingInfoService.bySplit(List.of(whole), List.of()))
                .containsExactly(new ChannelPaymentApi.ShippingPackageDto(null, null, "次卡*1", null, ""));

        List<PaySplitMapper.PaySplitRow> two = List.of(split("T_01", "S1"), split("T_02", "S2"));
        assertThat(ShippingInfoService.bySplit(List.of(whole), two))
                .extracting(ChannelPaymentApi.ShippingPackageDto::splitNo)
                .containsExactly("T_01", "T_02");

        List<PaymentShippingApi.ShippingPackage> many = new java.util.ArrayList<>();
        for (int i = 0; i < 16; i++) {
            many.add(new PaymentShippingApi.ShippingPackage("A" + i, "SF", "x", null, "S1"));
        }
        many.add(new PaymentShippingApi.ShippingPackage("B", "YTO", "x", null, "S2"));
        List<ChannelPaymentApi.ShippingPackageDto> out = ShippingInfoService.bySplit(many, two);
        assertThat(out).hasSize(16);
        assertThat(out.getLast()).isEqualTo(new ChannelPaymentApi.ShippingPackageDto("B", "YTO", "x", null, "T_02"));
    }

    private static PaySplitMapper.PaySplitRow split(String splitNo, String orderNo) {
        PaySplitMapper.PaySplitRow r = new PaySplitMapper.PaySplitRow();
        r.splitNo = splitNo;
        r.orderNo = orderNo;
        return r;
    }
}
