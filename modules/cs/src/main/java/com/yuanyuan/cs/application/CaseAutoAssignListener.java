package com.yuanyuan.cs.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.cs.CaseCreated;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** 建单提交后自动分派（客服 §6）。队列是 MANUAL 或没有成员时什么都不做。 */
@Component
class CaseAutoAssignListener {

    private static final String CONSUMER = "cs.auto-assign";

    private final ConsumedEventGuard guard;
    private final CaseSlaService service;

    CaseAutoAssignListener(ConsumedEventGuard guard, CaseSlaService service) {
        this.guard = guard;
        this.service = service;
    }

    @ApplicationModuleListener
    void on(CaseCreated event) {
        if (guard.firstTime(event.eventId(), CONSUMER)) {
            service.autoAssign(event.caseNo());
        }
    }
}
