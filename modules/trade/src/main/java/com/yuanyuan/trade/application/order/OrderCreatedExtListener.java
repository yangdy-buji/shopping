package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.trade.api.OrderTagApi;
import com.yuanyuan.trade.domain.ext.OrderCreatedExt;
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

    /** 全部行的标签与属性；业务身份取事件的 bizCode（父单级为各子单身份的公共祖先，平台 SPI 计划 A3），存量事件为空时取站点身份。 */
    static BizContext context(OrderCreated e) {
        ExtFacts facts =
                ExtFacts.of(BizIdentityApi.forExtensions(e.bizCode(), 0L, null)).documentNo(e.bizNo());
        for (OrderLineBrief l : e.lines()) {
            facts.lineTags(l.tagsOrEmpty()).lineAttrs(l.extAttrs() == null ? Map.of() : l.extAttrs());
        }
        return facts.build();
    }
}
