package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.DeliveryStatus;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * 发货单状态的出库分区（UAT E18，变更 iteration-5 #722）：每个状态必须且只能属于“未出库”（api {@link DeliveryStatus#AWAITING_OUTBOUND}，
 * 已占 committed、尚未出库扣减）或“已结束出库流程”（SETTLED）。新增状态没归类时这里失败，避免库存对账等外部口径再漏状态。
 */
class DeliveryStatusPartitionTest {

    @Test
    void everyStatusIsEitherAwaitingOutboundOrSettled() {
        Set<String> awaiting = DeliveryStatus.awaitingOutboundNames();
        for (DeliveryStatus s : DeliveryStatus.values()) {
            boolean a = awaiting.contains(s.name());
            boolean settled = FulfillmentStore.SETTLED.contains(s.name());
            assertThat(a ^ settled).as("%s 必须且只能属于未出库或已结束之一", s).isTrue();
        }
    }

    @Test
    void awaitingOutboundIncludesProviderPickupAndIsTheInterceptableSet() {
        assertThat(DeliveryStatus.AWAITING_OUTBOUND).contains(DeliveryStatus.PENDING_PROVIDER_PICKUP);
        assertThat(FulfillmentStore.INTERCEPTABLE).isEqualTo(DeliveryStatus.awaitingOutboundNames());
        // FTC 延迟与超期只看 UNSHIPPED（送装一体的日期由买家选定），它是未出库的子集
        assertThat(DeliveryStatus.awaitingOutboundNames()).containsAll(FulfillmentStore.UNSHIPPED);
        assertThat(FulfillmentStore.UNSHIPPED)
                .doesNotContain(
                        DeliveryStatus.PENDING_PROVIDER_PICKUP.name(),
                        // 门店自提不计发货超期（cn-#144）
                        DeliveryStatus.PENDING_PICKUP_PREP.name(),
                        DeliveryStatus.READY_FOR_PICKUP.name(),
                        // 即时配送由骑手送，超时另有没人接单提醒（cn-#170）
                        DeliveryStatus.PENDING_INSTANT_PREP.name(),
                        DeliveryStatus.READY_FOR_RIDER.name());
    }

    @Test
    void namesAreStableAndUnmodifiable() {
        assertThat(DeliveryStatus.awaitingOutboundNames())
                .isEqualTo(Arrays.stream(new DeliveryStatus[] {
                            DeliveryStatus.PENDING_LABEL,
                            DeliveryStatus.PENDING_SELLER_SHIP,
                            DeliveryStatus.PENDING_PROVIDER_PICKUP,
                            DeliveryStatus.PENDING_PICKUP_PREP,
                            DeliveryStatus.READY_FOR_PICKUP,
                            DeliveryStatus.PENDING_INSTANT_PREP,
                            DeliveryStatus.READY_FOR_RIDER,
                            DeliveryStatus.LABELED,
                            DeliveryStatus.PARTIALLY_SHIPPED
                        })
                        .map(Enum::name)
                        .collect(Collectors.toSet()));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> DeliveryStatus.AWAITING_OUTBOUND.add(DeliveryStatus.SHIPPED))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
