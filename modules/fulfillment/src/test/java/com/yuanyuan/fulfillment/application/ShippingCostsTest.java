package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ProviderOption;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShippingCostView;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 实际运费入账（cn-#126）：差额只记一次、查不到延后、只查支持的提供方。 */
@SuppressWarnings("unchecked")
class ShippingCostsTest {

    static final Currency CNY = Currency.getInstance("CNY");

    final StoreFixture f = new StoreFixture();
    final ChannelLogisticsApi channel = mock(ChannelLogisticsApi.class);
    final FeatureFlags flags = mock(FeatureFlags.class);
    final ShippingCosts costs = new ShippingCosts(f.store, channel, flags, f.tx);
    final PackageRow p = pkg();

    @BeforeEach
    void setUp() {
        when(flags.isOn(ShippingCosts.FLAG)).thenReturn(true);
        when(channel.providerOptions())
                .thenReturn(List.of(
                        new ProviderOption("kdniao", true, null),
                        new ProviderOption("broken", false, null),
                        new ProviderOption("sf", false, null)));
        when(channel.reportsShippingCost("sf")).thenReturn(true);
        when(channel.reportsShippingCost("broken")).thenThrow(new IllegalStateException("not loaded"));
        when(f.packages.selectList(any(Wrapper.class))).thenReturn(List.of(p));
        when(f.packages.selectOne(any(Wrapper.class))).thenReturn(p);
        when(f.packages.update(isNull(), any(Wrapper.class))).thenReturn(1);
    }

    @Test
    void booksTheDifferenceFromWhatIsAlreadyBooked() {
        // 打单记了 5.00，承运商补收过 1.50；实际 18.50 → 再记 12.00
        p.postageCost = new BigDecimal("5.00");
        p.costAdjustment = new BigDecimal("1.50");
        answer("18.50");
        assertThat(costs.collect()).isEqualTo(1);
        ShippingLabelCharged e = published();
        assertThat(e.chargeType()).isEqualTo("ADJUSTMENT");
        assertThat(e.amount()).isEqualTo(Money.of("12.00", CNY));
        assertThat(e.orderNo()).isEqualTo("PO1-1");
        assertThat(e.bizCode()).isEqualTo("vsshop.2c");
        verify(channel).queryShippingCost("sf", "SF", "SF1");
    }

    @Test
    void lowerActualCostGivesTheDifferenceBackAndReturnsBelongToTheAftersale() {
        p.postageCost = new BigDecimal("20.00");
        p.direction = "RETURN";
        p.bizNo = "AS1";
        answer("18.50");
        costs.collect();
        ShippingLabelCharged e = published();
        assertThat(e.amount()).isEqualTo(Money.of("-1.50", CNY));
        assertThat(e.orderNo()).isNull();
        assertThat(e.aftersaleNo()).isEqualTo("AS1");
    }

    @Test
    void equalCostIsRecordedWithoutAnEvent() {
        p.postageCost = new BigDecimal("18.50");
        answer("18.50");
        assertThat(costs.collect()).isEqualTo(1);
        verify(f.packages, times(1)).update(isNull(), any(Wrapper.class));
        verifyNoInteractions(f.publisher);
    }

    @Test
    void aPackageIsNeverBookedTwice() {
        answer("18.50");
        // 查询期间另一次已入账
        p.actualCostAt = LocalDateTime.of(2026, 12, 1, 0, 0);
        assertThat(costs.collect()).isZero();
        // 读到未入账、条件更新却没改到行
        p.actualCostAt = null;
        when(f.packages.update(isNull(), any(Wrapper.class))).thenReturn(0);
        assertThat(costs.collect()).isZero();
        // 查询期间作废
        p.status = "VOIDED";
        assertThat(costs.collect()).isZero();
        verifyNoInteractions(f.publisher);
    }

    @Test
    void missingFailedOrForeignCurrencyCostsWaitForTheNextTry() {
        when(channel.queryShippingCost(any(), any(), any()))
                .thenReturn(Optional.empty())
                .thenThrow(new IllegalStateException("down"))
                .thenReturn(Optional.of(new ShippingCostView("SF", "SF1", Money.usd("3.00"), null)));
        for (int i = 0; i < 3; i++) {
            assertThat(costs.collect()).isZero();
        }
        ArgumentCaptor<Wrapper<PackageRow>> updates = ArgumentCaptor.forClass(Wrapper.class);
        verify(f.packages, times(3)).update(isNull(), updates.capture());
        assertThat(updates.getAllValues())
                .allSatisfy(u -> assertThat(u.getSqlSet()).contains("cost_next_query_at", "cost_query_attempts + 1"));
        verifyNoInteractions(f.publisher);
    }

    @Test
    void nothingHappensWhenOffOrNoProviderReportsCosts() {
        when(flags.isOn(ShippingCosts.FLAG)).thenReturn(false);
        assertThat(costs.collect()).isZero();
        verifyNoInteractions(channel);
        when(flags.isOn(ShippingCosts.FLAG)).thenReturn(true);
        when(channel.reportsShippingCost("sf")).thenReturn(false);
        assertThat(costs.collect()).isZero();
        verify(f.packages, never()).selectList(any(Wrapper.class));
    }

    private void answer(String total) {
        when(channel.queryShippingCost("sf", "SF", "SF1"))
                .thenReturn(
                        Optional.of(new ShippingCostView("SF", "SF1", Money.of(total, CNY), new BigDecimal("52.91"))));
    }

    private ShippingLabelCharged published() {
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(f.publisher).publishEvent(event.capture());
        return (ShippingLabelCharged) event.getValue();
    }

    private static PackageRow pkg() {
        PackageRow p = new PackageRow();
        p.packageNo = "PK1";
        p.direction = "OUTBOUND";
        p.bizNo = "DL1";
        p.orderNo = "PO1-1";
        p.bizCode = "vsshop.2c";
        p.sellerId = 1L;
        p.provider = "sf";
        p.carrierCode = "SF";
        p.trackingNo = "SF1";
        p.currency = "CNY";
        p.status = "OUTBOUND";
        p.costQueryAttempts = 0;
        return p;
    }
}
