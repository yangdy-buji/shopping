package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackageInput;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackageLine;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentSettingRow;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

/** 回归（全面 review 缺陷）：自动打单不被关闭自动打单的卖家饿死；抢占后的意外异常记失败、不留租约。 */
@SuppressWarnings({"unchecked", "rawtypes"})
class LabelServiceTest {

    final StoreFixture f = new StoreFixture();
    final AddressVerifier verifier = mock(AddressVerifier.class);
    final LabelPurchaser purchaser = mock(LabelPurchaser.class);
    final LabelFiles files = mock(LabelFiles.class);
    final LabelService labels = new LabelService(
            f.store,
            purchaser,
            new VoidService(f.store, mock(com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.class), f.tx),
            files,
            verifier,
            f.tx,
            mock(ObjectProvider.class));

    @Test
    void autoLabelExcludesSellersThatTurnedAutoLabelOffInTheQuery() {
        FulfillmentSettingRow off = new FulfillmentSettingRow();
        off.sellerId = 7L;
        when(f.settings.selectList(any(Wrapper.class))).thenReturn(List.of(off));
        when(f.deliveries.selectList(any(Wrapper.class))).thenReturn(List.of());

        labels.autoLabelDue(100);

        ArgumentCaptor<Wrapper> query = ArgumentCaptor.forClass(Wrapper.class);
        verify(f.deliveries).selectList(query.capture());
        assertThat(query.getValue().getSqlSegment()).contains("seller_id NOT IN");
        assertThat(((AbstractWrapper) query.getValue()).getParamNameValuePairs())
                .containsValue(7L);
    }

    @Test
    void autoLabelWithoutDisabledSellersDoesNotAddTheFilter() {
        when(f.settings.selectList(any(Wrapper.class))).thenReturn(List.of());
        when(f.deliveries.selectList(any(Wrapper.class))).thenReturn(List.of());

        labels.autoLabelDue(100);

        ArgumentCaptor<Wrapper> query = ArgumentCaptor.forClass(Wrapper.class);
        verify(f.deliveries).selectList(query.capture());
        assertThat(query.getValue().getSqlSegment()).doesNotContain("seller_id");
    }

    @Test
    void unexpectedErrorAfterClaimRecordsAFailureInsteadOfLeavingTheLease() {
        givenPendingDelivery();
        when(f.deliveries.update(isNull(), any(Wrapper.class))).thenReturn(1);
        // 没有发货地址：组装购买请求时抛出（抢占之后）
        when(f.warehouses.listWarehouses(anyLong())).thenReturn(List.of());

        assertThatThrownBy(() -> labels.label("DL1", List.of(), true))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(FulfillmentError.FUL_STATE_INVALID.name()));

        ArgumentCaptor<Wrapper> updates = ArgumentCaptor.forClass(Wrapper.class);
        verify(f.deliveries, times(2)).update(isNull(), updates.capture());
        AbstractWrapper failed = (AbstractWrapper) updates.getAllValues().getLast();
        assertThat(failed.getSqlSet()).contains("label_fail_reason").contains("auto_label_at");
        assertThat(failed.getParamNameValuePairs()).containsValue("PROVIDER_ERROR");
        verify(purchaser, never()).buy(any());
    }

    @Test
    void invalidManualPackageSplitIsRejectedBeforeClaiming() {
        givenPendingDelivery();
        List<PackageInput> overrides =
                List.of(new PackageInput("DL1", 1, List.of(new PackageLine(11L, Quantity.of(5))), null, null));

        assertThatThrownBy(() -> labels.label("DL1", overrides, true))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.name()));

        verify(f.deliveries, never()).update(isNull(), any(Wrapper.class));
    }

    @Test
    void failureKeepsTheProvidersExplanation() {
        givenPendingDelivery();
        givenWarehouse();
        when(f.deliveries.update(isNull(), any(Wrapper.class))).thenReturn(1);
        when(purchaser.buy(any()))
                .thenReturn(LabelPurchaser.Outcome.fail(
                        com.yuanyuan.fulfillment.api.LabelFailReason.INSUFFICIENT_BALANCE, "105 没有可用套餐"));

        assertThat(labels.label("DL1", List.of(), true).success()).isFalse();

        ArgumentCaptor<Wrapper> updates = ArgumentCaptor.forClass(Wrapper.class);
        verify(f.deliveries, times(2)).update(isNull(), updates.capture());
        AbstractWrapper failed = (AbstractWrapper) updates.getAllValues().getLast();
        assertThat(failed.getSqlSet()).contains("label_fail_detail");
        assertThat(failed.getParamNameValuePairs()).containsValue("105 没有可用套餐");
        verify(files, never()).keep(any());
    }

    private void givenWarehouse() {
        com.yuanyuan.fulfillment.infrastructure.ShipFromAddressRow from =
                new com.yuanyuan.fulfillment.infrastructure.ShipFromAddressRow();
        from.warehouseId = 1L;
        when(f.shipFrom.selectOne(any(Wrapper.class))).thenReturn(from);
    }

    private void givenPendingDelivery() {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.deliveryNo = "DL1";
        d.orderNo = "O1";
        d.sellerId = 1L;
        d.warehouseId = 1L;
        d.status = "PENDING_LABEL";
        d.version = 3;
        d.labelAttempts = 0;
        d.riskHold = false;
        d.receiverSnapshot = new byte[] {1};
        when(f.deliveries.selectOne(any(Wrapper.class))).thenReturn(d);
        DeliveryItemRow i = new DeliveryItemRow();
        i.deliveryNo = "DL1";
        i.itemId = 11L;
        i.quantity = new BigDecimal("2");
        i.shippedQuantity = BigDecimal.ZERO;
        i.interceptedQuantity = BigDecimal.ZERO;
        i.payAmount = new BigDecimal("20.00");
        i.weightLb = new BigDecimal("0.5");
        when(f.deliveryItems.selectList(any(Wrapper.class))).thenReturn(List.of(i));
        when(f.packages.selectList(any(Wrapper.class))).thenReturn(List.of());
        when(f.cipher.decrypt(any())).thenReturn("""
                {"name":"Ann","street1":"1 Main St","city":"San Francisco","state":"CA","zip":"94110","country":"US"}
                """.getBytes(StandardCharsets.UTF_8));
        // 地址校验渠道不可用：降级跳过
        when(verifier.verify(any())).thenThrow(new BizException(CommonError.COMMON_INVALID_ARGUMENT));
    }
}
