package com.yuanyuan.trade.application.order;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import com.yuanyuan.trade.api.OrderTagApi;
import com.yuanyuan.trade.domain.ext.OrderCreatedExt;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 一期没有生产实现（变更 iteration-5 #502），这里用测试实现证明调用点：命中写订单标，失败跳过不影响订单。 */
class OrderCreatedExtListenerTest {

    @Extension(point = OrderCreatedExt.class, match = "tag:plat.oversize")
    static class AttentionOnOversize extends PlatformExtension implements OrderCreatedExt {
        @Override
        public List<TagRequest> onCreated(OrderCreated event) {
            return List.of(new TagRequest(OrderTagApi.ORDER, "S1", "plat.cs_attention", "true"));
        }
    }

    @Extension(point = OrderCreatedExt.class, match = "tag:plat.lithium_battery")
    static class Boom extends PlatformExtension implements OrderCreatedExt {
        @Override
        public List<TagRequest> onCreated(OrderCreated event) {
            throw new IllegalStateException("boom");
        }
    }

    final OrderTagApi tags = mock(OrderTagApi.class);
    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);

    OrderCreatedExtListenerTest() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
    }

    private OrderCreatedExtListener listener() {
        return new OrderCreatedExtListener(ExtensionExecutor.of(new AttentionOnOversize(), new Boom()), tags, guard);
    }

    private static OrderCreated event(Map<String, String> lineTags) {
        return new OrderCreated(
                "e1",
                "P1",
                Instant.now(),
                7L,
                "CART",
                List.of(),
                List.of("S1"),
                List.of(new OrderLineBrief(
                        "S1",
                        1L,
                        "GOODS",
                        null,
                        2L,
                        3L,
                        "T",
                        null,
                        new Quantity(BigDecimal.ONE),
                        Money.usd(BigDecimal.ONE),
                        Money.usd(BigDecimal.ONE),
                        Map.of(),
                        lineTags)),
                List.of(),
                Money.usd(BigDecimal.ONE),
                Instant.now(),
                Map.of(),
                Map.of(),
                false,
                "self.vsmall.2c");
    }

    @Test
    void matchWritesOrderTagAsSystem() {
        listener().on(event(Map.of("plat.oversize", "true")));
        verify(tags)
                .tag(eq(OrderTagApi.ORDER), eq("S1"), eq("plat.cs_attention"), eq("true"), eq("SYSTEM"), any(), eq(0L));
    }

    @Test
    void noMatchWritesNothing() {
        listener().on(event(Map.of()));
        verify(tags, never()).tag(any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void failureIsSkippedAndOtherExtensionsStillRun() {
        listener().on(event(Map.of("plat.lithium_battery", "true", "plat.oversize", "true")));
        verify(tags)
                .tag(eq(OrderTagApi.ORDER), eq("S1"), eq("plat.cs_attention"), eq("true"), eq("SYSTEM"), any(), eq(0L));
    }

    @Test
    void eventsWithoutTagsFromBeforeTheDeployAreTreatedAsNoTags() {
        listener().on(event(null));
        verify(tags, never()).tag(any(), any(), any(), any(), any(), any(), anyLong());
    }
}
