package com.yuanyuan.trade.application.order;

import com.yuanyuan.events.product.ProductRecallOpened;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * ProductRecallOpened → 登记召回触达任务并立即推进第一轮（小召回不必等定时任务）；余下批次与补扫由 trade.recall-notice 完成。
 * 不开外层事务：推进的每一步是独立短事务；登记幂等（INSERT IGNORE），重投只会再推进一轮。
 */
@Component
class RecallNoticeListener {

    private final RecallNoticeService notices;

    RecallNoticeListener(RecallNoticeService notices) {
        this.notices = notices;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ProductRecallOpened e) {
        notices.open(e.recallNo(), e.productIds(), e.offerIds(), e.remedy(), e.title());
        notices.runOnce(e.recallNo());
    }
}
