package com.yuanyuan.product.application.offer;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.config.ExtDefinitionChanged;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** 定义的能力或状态变更（复核通过、废弃、退役）后重算持有该标签的实体（专题“模型扩展与打标”§4）。 */
@Component
class ExtDefinitionListener {

    private static final String CONSUMER = "product.ext-definition";

    private final ConsumedEventGuard guard;
    private final EntityTagService tags;

    ExtDefinitionListener(ConsumedEventGuard guard, EntityTagService tags) {
        this.guard = guard;
        this.tags = tags;
    }

    @ApplicationModuleListener
    void on(ExtDefinitionChanged event) {
        if (guard.firstTime(event.eventId(), CONSUMER)) {
            tags.rematerializeHolders(event.code());
        }
    }
}
