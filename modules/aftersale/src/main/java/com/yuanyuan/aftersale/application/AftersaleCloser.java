package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.log.BizLogContext;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.cs.api.CsCaseInternalApi.OpenSystemCaseCommand;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.events.aftersale.AftersaleClosed;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 售后单的关闭与转客服（从 AftersaleFlow 拆出，供建单、拦截、退货验收、超时与事件监听共用，避免协作类之间循环依赖）：
 * 关闭时释放行锁、运费锁、自动完成与发货单暂停并作废未用面单；转客服按“来源类型 + 售后单号”幂等，售后单状态不变。
 */
@Component
class AftersaleCloser {

    private static final Logger log = LoggerFactory.getLogger(AftersaleCloser.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final RefundFlow refund;
    private final FulfillmentApi fulfillment;
    private final CsCaseInternalApi cs;

    AftersaleCloser(
            AftersaleSupport s,
            AftersaleStore store,
            RefundFlow refund,
            FulfillmentApi fulfillment,
            CsCaseInternalApi cs) {
        this.s = s;
        this.store = store;
        this.refund = refund;
        this.fulfillment = fulfillment;
        this.cs = cs;
    }

    // ================================================================ 关闭与转客服

    /** 关闭：释放行锁、运费锁、自动完成暂停与发货单暂停，作废未使用的退货面单，发 AftersaleClosed。 */
    void close(Agg a, String reason, Actor actor, AftersaleAction action, String content) {
        // 售后关单（含 worker 超时关单）期间日志带原子单业务身份（MDC biz_code，平台 SPI A7，platform-spi #67）
        try (BizLogContext.Scope ignored = BizLogContext.open(a.o.bizCode)) {
            closeInScope(a, reason, actor, action, content);
        }
    }

    private void closeInScope(Agg a, String reason, Actor actor, AftersaleAction action, String content) {
        OrderRow o = a.o;
        o.closeReason = reason;
        store.move(a, AftersaleStatus.CLOSED, null, null, actor, action, content);
        refund.releaseAll(a);
        ReturnShipmentRow r = a.shipment;
        if (r != null && r.labelUrl != null && r.shippedAt == null && !Boolean.TRUE.equals(r.labelVoided)) {
            // 只在本事务内登记作废（履约 VoidService），渠道作废在提交后调用，不在售后单行锁内（变更 iteration-4 #193）
            fulfillment.voidReturnLabel(o.aftersaleNo);
            r.labelVoided = true;
            r.updatedAt = s.nowUtc();
            store.misc.updateShipment(r);
            r.version++;
        }
        s.publisher.publishEvent(new AftersaleClosed(
                DomainEvent.newEventId(),
                o.aftersaleNo,
                s.now(),
                o.aftersaleNo,
                o.orderNo,
                o.userId,
                reason,
                o.bizCode));
    }

    /** 转客服（幂等：来源类型 + 售后单号）；售后单状态不变，工单号写入售后单与时间线。 */
    String openCase(Agg a, String sourceType, String subject, Priority priority) {
        // 转客服（含 worker 超时转客服）期间日志带原子单业务身份（MDC biz_code，平台 SPI A7，platform-spi #67）
        try (BizLogContext.Scope ignored = BizLogContext.open(a.o.bizCode)) {
            return openCaseInScope(a, sourceType, subject, priority);
        }
    }

    private String openCaseInScope(Agg a, String sourceType, String subject, Priority priority) {
        OrderRow o = a.o;
        String caseNo = cs.openSystemCase(new OpenSystemCaseCommand(
                sourceType, o.aftersaleNo, o.orderNo, o.aftersaleNo, o.userId, o.sellerId, subject, priority));
        if (caseNo != null && !caseNo.equals(o.caseNo)) {
            o.caseNo = caseNo;
            store.save(o);
        }
        store.log(
                o.aftersaleNo,
                Actor.SYSTEM,
                AftersaleAction.TRANSFERRED_TO_CS,
                null,
                null,
                sourceType + " " + caseNo,
                null,
                false);
        log.info("aftersale {} transferred to cs: {} {}", o.aftersaleNo, sourceType, caseNo);
        return caseNo;
    }
}
