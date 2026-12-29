package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OrderEventsTest {

    /** 旧订单的商品快照没有类目、甚至缺其他字段，发事件时按没有类目处理。 */
    @Test
    void categoryIsOptionalInOldSnapshots() {
        assertThat(OrderEvents.categoryId(null)).isNull();
        assertThat(OrderEvents.categoryId("{}")).isNull();
        assertThat(OrderEvents.categoryId("{\"productId\":7,\"brand\":\"x\"}")).isNull();
        assertThat(OrderEvents.categoryId("{\"productId\":7,\"categoryId\":88}"))
                .isEqualTo(88L);
    }
}
