package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 回归（全面 review 缺陷）：渠道异步作废结果与同步回写并发时，VOID_REFUND 退费事件只发一次。 */
class VoidServiceTest {

    final StoreFixture f = new StoreFixture();
    final VoidService voids = new VoidService(f.store, mock(ChannelLogisticsApi.class), f.tx);

    PackageRow submitted() {
        PackageRow p = new PackageRow();
        p.packageNo = "PK1";
        p.direction = "OUTBOUND";
        p.orderNo = "O1";
        p.bizNo = "DL1";
        p.sellerId = 1L;
        p.provider = "easypost";
        p.providerShipmentId = "shp_1";
        p.postageCost = new BigDecimal("7.10");
        p.voidStatus = "SUBMITTED";
        return p;
    }

    @Test
    @SuppressWarnings("unchecked")
    void refundedResultLosingTheConditionalUpdateDoesNotPublishTwice() {
        when(f.packages.selectOne(any(Wrapper.class))).thenReturn(submitted());
        when(f.packages.update(isNull(), any(Wrapper.class))).thenReturn(0);

        voids.onResult("shp_1", "REFUNDED");

        verify(f.publisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void refundedResultWinningTheUpdatePublishesOneRefund() {
        when(f.packages.selectOne(any(Wrapper.class))).thenReturn(submitted());
        when(f.packages.update(isNull(), any(Wrapper.class))).thenReturn(1);

        voids.onResult("shp_1", "REFUNDED");

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(f.publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isInstanceOfSatisfying(ShippingLabelCharged.class, e -> {
            assertThat(e.chargeType()).isEqualTo("VOID_REFUND");
            assertThat(e.orderNo()).isEqualTo("O1");
        });
    }
}
