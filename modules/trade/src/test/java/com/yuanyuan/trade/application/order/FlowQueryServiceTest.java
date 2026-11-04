package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.trade.api.FlowQueryApi.FlowView;
import com.yuanyuan.trade.api.FlowQueryApi.StageView;
import com.yuanyuan.trade.infrastructure.FlowStatsMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class FlowQueryServiceTest {

    private static FlowStatsMapper.FlowCount count(String type, String status, long n) {
        FlowStatsMapper.FlowCount c = new FlowStatsMapper.FlowCount();
        c.orderFlowType = type;
        c.status = status;
        c.orders = n;
        return c;
    }

    private List<FlowView> flows() {
        FlowStatsMapper stats = mock(FlowStatsMapper.class);
        when(stats.countInFlight())
                .thenReturn(List.of(count("PHYSICAL_PLATFORM", "WAIT_SHIP", 3), count("VOUCHER", "SHIPPED", 2)));
        SysConfig config = mock(SysConfig.class);
        when(config.getString(anyString(), any())).thenAnswer(i -> "value-of-" + i.getArgument(0));
        return new FlowQueryService(stats, config).listFlows();
    }

    private static FlowView flow(List<FlowView> all, String type) {
        return all.stream()
                .filter(f -> f.orderFlowType().equals(type))
                .findFirst()
                .orElseThrow();
    }

    private static StageView stage(FlowView f, String code) {
        return f.stages().stream()
                .filter(s -> s.code().equals(code))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void listsTheFivePhaseOneFlowsWithInFlightCounts() {
        List<FlowView> all = flows();

        assertThat(all)
                .extracting(FlowView::orderFlowType)
                .containsExactly(
                        "PHYSICAL_PLATFORM", "PHYSICAL_SELLER", "PHYSICAL_WITH_INSTALL", "VOUCHER", "CREDENTIAL");
        FlowView physical = flow(all, "PHYSICAL_PLATFORM");
        assertThat(physical.inFlightOrders()).isEqualTo(3);
        assertThat(stage(physical, "WAIT_SHIP").orders()).isEqualTo(3);
        assertThat(flow(all, "PHYSICAL_SELLER").inFlightOrders()).isZero();
    }

    @Test
    void actionsAndLabelsComeFromTheSameBuiltinFlowUsedAtRuntime() {
        List<FlowView> all = flows();

        StageView shipped = stage(flow(all, "PHYSICAL_PLATFORM"), "SHIPPED");
        assertThat(shipped.buyerLabel()).isEqualTo("Shipped");
        assertThat(shipped.actions().get("BUYER")).contains("VIEW_LOGISTICS");
        StageView voucher = stage(flow(all, "VOUCHER"), "SHIPPED");
        assertThat(voucher.buyerLabel()).isEqualTo("Ready to use");
        assertThat(voucher.actions().get("BUYER")).contains("VIEW_CODE").doesNotContain("VIEW_LOGISTICS");
    }

    @Test
    void timeoutsShowTheConfigKeyAndCurrentValue() {
        StageView waitPay = stage(flow(flows(), "PHYSICAL_PLATFORM"), "WAIT_PAY");

        assertThat(waitPay.timeouts()).anySatisfy(t -> {
            assertThat(t.configKey()).isEqualTo("trade.pay-timeout");
            assertThat(t.currentValue()).isEqualTo("value-of-trade.pay-timeout");
        });
        assertThat(waitPay.nextStages()).containsExactlyInAnyOrder("WAIT_SHIP", "CLOSED");
    }
}
