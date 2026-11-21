package com.yuanyuan.user.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.user.api.PrivacyRequestType;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import com.yuanyuan.user.domain.PrivacyRules;
import com.yuanyuan.user.infrastructure.PrivacyRequestRow;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 隐私请求派发（隐私与合规“权利请求编排”第 3 步；一期收尾 A1，设计变更 iteration-4 #305）：验证通过后在提交的同一事务内
 * 按 data_inventory 登记各模块任务并发布 PrivacyRequestCreated（事件发布登记，与业务同事务落库）。
 * <ul>
 *   <li>访问 / 导出、删除：{@link PrivacyStore#HANDLER_MODULES} 各一条 PENDING 任务（payment 为一期收尾切片 F #398，fulfillment 为 iteration-5 #284）；</li>
 *   <li>删除：data_inventory 中按法律或税务豁免保留的模块（交易、售后、结算）各登记一条 NOT_APPLICABLE 并写明保留原因，
 *       不派发处理器（主流电商做法：订单与支付记录按会计、税务要求保留）；</li>
 *   <li>更正：只登记 user 的 CORRECT 任务（运营在后台核对更正后标记完成），不发事件。</li>
 * </ul>
 */
@Component
class PrivacyDispatcher {

    private final PrivacyStore store;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    PrivacyDispatcher(PrivacyStore store, ApplicationEventPublisher events, Clock clock) {
        this.store = store;
        this.events = events;
        this.clock = clock;
    }

    void dispatch(PrivacyRequestRow r) {
        PrivacyRequestType type = PrivacyRequestType.valueOf(r.type);
        String action = PrivacyRules.taskAction(type);
        if (action == null) {
            return;
        }
        TaskAction a = TaskAction.valueOf(action);
        if (a == TaskAction.CORRECT) {
            store.insertTask(r.requestNo, "user", a, TaskStatus.PENDING, null);
            return;
        }
        for (String m : PrivacyStore.HANDLER_MODULES) {
            store.insertTask(r.requestNo, m, a, TaskStatus.PENDING, null);
        }
        if (a == TaskAction.DELETE) {
            for (Map.Entry<String, String> e : retainedModules().entrySet()) {
                store.insertTask(r.requestNo, e.getKey(), a, TaskStatus.NOT_APPLICABLE, e.getValue());
            }
        }
        publish(r, action, PrivacyStore.HANDLER_MODULES);
    }

    /** 重新派发：只给仍待处理 / 失败的模块（后台“重试”）。 */
    void redispatch(PrivacyRequestRow r, List<String> modules) {
        String action = PrivacyRules.taskAction(PrivacyRequestType.valueOf(r.type));
        List<String> handled = new ArrayList<>(modules);
        handled.retainAll(PrivacyStore.HANDLER_MODULES);
        if (action == null || "CORRECT".equals(action) || handled.isEmpty()) {
            return;
        }
        publish(r, action, handled);
    }

    private void publish(PrivacyRequestRow r, String action, List<String> modules) {
        events.publishEvent(new PrivacyRequestCreated(
                DomainEvent.newEventId(),
                r.requestNo,
                clock.instant(),
                r.requestNo,
                r.type,
                action,
                r.subjectUserId == null ? 0 : r.subjectUserId,
                r.subjectEmailHash,
                r.dueAt == null ? null : r.dueAt.toInstant(ZoneOffset.UTC),
                List.copyOf(modules),
                BizCoded.NONE));
    }

    /** 数据清单中不由处理器执行、只按法定保留的模块 → 保留原因（取该模块第一条）。 */
    Map<String, String> retainedModules() {
        Map<String, String> out = new LinkedHashMap<>();
        for (PrivacyStore.InventoryRow i : store.inventory()) {
            if (PrivacyStore.RETAINED.equals(i.handler()) && !PrivacyStore.HANDLER_MODULES.contains(i.module())) {
                out.putIfAbsent(i.module(), i.retainedReason());
            }
        }
        return out;
    }
}
