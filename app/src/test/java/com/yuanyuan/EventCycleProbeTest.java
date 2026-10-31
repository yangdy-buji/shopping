package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

/**
 * 记录设计与工具的一个冲突（待确认）：设计允许“商品 → 库存（同步只读）”且“库存订阅商品的 OfferChanged 事件”，
 * Spring Modulith 把事件监听也计为模块依赖，两者合起来构成 product ↔ inventory 循环，verify() 失败。
 * 交易 ↔ 履约（同步 holdSlot + 订阅 OrderPaid）同理。解决方案确定后，本测试随之调整。
 */
class EventCycleProbeTest {

    @Test
    void reverseEventSubscriptionIsReportedAsCycle() {
        ApplicationModules fixture = ApplicationModules.of("fixture.modulith.eventcycle", ModularityTest.INCLUDE_ALL);
        assertThatThrownBy(fixture::verify).hasMessageContaining("Cycle");
    }
}
