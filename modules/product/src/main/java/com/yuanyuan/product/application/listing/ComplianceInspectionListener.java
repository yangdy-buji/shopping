package com.yuanyuan.product.application.listing;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 合规巡检的事件增量（管理后台 #5，变更 iteration-5 #490）：巡检看的是产品的标题、卖点、图文与合规属性，所以产品编辑时巡检它在售的 offer，offer 上架时巡检这个 offer。
 * 打标（OfferChanged EDITED tags）、改价、改库存不触发。只开案不自动处置，与全量相同。每日全量保留兜底。
 */
@Component
class ComplianceInspectionListener {

    static final String CONSUMER = "product.compliance-inspection-incremental";

    private final ConsumedEventGuard guard;
    private final ComplianceRulesService service;

    ComplianceInspectionListener(ConsumedEventGuard guard, ComplianceRulesService service) {
        this.guard = guard;
        this.service = service;
    }

    @ApplicationModuleListener
    void on(OfferChanged e) {
        if (e.changeType() == OfferChangeType.ON_SHELF && guard.firstTime(e.eventId(), CONSUMER)) {
            service.scanOffer(e.offerId());
        }
    }

    @ApplicationModuleListener
    void on(ProductChanged e) {
        if (e.changeType() == ProductChangeType.EDITED && guard.firstTime(e.eventId(), CONSUMER)) {
            service.scanProduct(e.productId());
        }
    }
}
