package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.ext.ExtensionExecutor;
import com.yuanyuan.common.ext.TagContext;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.trade.api.OrderTagApi;
import com.yuanyuan.trade.domain.ext.OrderCreatedExt;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** OrderCreatedExt 的调用点（专题 §9.3）：把扩展要求的订单标写入 OrderTagApi，来源 SYSTEM，重复写值不变无副作用。 */
@Component
class OrderCreatedExtListener {

    static final String CONSUMER = "trade.order-created-ext";

    private final ExtensionExecutor extensions;
    private final OrderTagApi tags;
    private final ConsumedEventGuard guard;

    OrderCreatedExtListener(ExtensionExecutor extensions, OrderTagApi tags, ConsumedEventGuard guard) {
        this.extensions = extensions;
        this.tags = tags;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(OrderCreated e) {
        List<List<OrderCreatedExt.TagRequest>> results =
                extensions.all(OrderCreatedExt.class, context(e), x -> x.onCreated(e));
        if (results.isEmpty() || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        for (List<OrderCreatedExt.TagRequest> requests : results) {
            for (OrderCreatedExt.TagRequest r : requests) {
                tags.tag(r.entityType(), r.entityNo(), r.code(), r.value(), "SYSTEM", "order-created:" + e.bizNo(), 0L);
            }
        }
    }

    static TagContext context(OrderCreated e) {
        Map<String, Map<String, String>> lineTags = new LinkedHashMap<>();
        Map<String, Map<String, String>> lineAttrs = new LinkedHashMap<>();
        for (OrderLineBrief l : e.lines()) {
            String key = String.valueOf(l.itemId());
            lineTags.put(key, l.tagsOrEmpty());
            lineAttrs.put(key, l.extAttrs() == null ? Map.of() : l.extAttrs());
        }
        return new TagContext(Map.of(), lineTags, lineAttrs, Map.of(), 0L, null);
    }
}
