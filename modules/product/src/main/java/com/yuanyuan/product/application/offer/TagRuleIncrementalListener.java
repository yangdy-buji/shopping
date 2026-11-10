package com.yuanyuan.product.application.offer;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 规则打标的事件增量（专题“模型扩展与打标”§8，变更 iteration-5 #489，取代 #353 的“只有每小时全量”）：产品新建、编辑、启用后马上按规则打标或撤标。
 * product.tag-rule-apply 每小时全量保留做兜底（规则本身改了、事件丢了）。
 */
@Component
class TagRuleIncrementalListener {

    static final String CONSUMER = "product.tag-rule-incremental";

    private final ConsumedEventGuard guard;
    private final EntityTagService service;

    TagRuleIncrementalListener(ConsumedEventGuard guard, EntityTagService service) {
        this.guard = guard;
        this.service = service;
    }

    @ApplicationModuleListener
    void on(ProductChanged e) {
        if (relevant(e.changeType()) && guard.firstTime(e.eventId(), CONSUMER)) {
            service.applyRulesFor(e.productId());
        }
    }

    /** 停产、封禁不改变类目、品牌与合规属性。 */
    static boolean relevant(ProductChangeType type) {
        return type == ProductChangeType.CREATED
                || type == ProductChangeType.EDITED
                || type == ProductChangeType.ACTIVATED;
    }
}
