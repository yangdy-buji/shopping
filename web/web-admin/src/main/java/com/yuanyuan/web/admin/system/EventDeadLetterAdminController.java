package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.event.EventDeadLetterStore;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * “系统设置 / 定时任务 / 事件死信”（变更 iteration-5 #822；权限 system:job，与定时任务页相同）：补投到上限被放弃的事件发布登记，
 * 查看与手动重投。移入死信在 worker（EventPublicationMaintenanceJob），这里只读死信表、把一条放回登记表，补投任务下一轮投出。
 * 不返回事件正文（可能含个人信息）。重投与审计同一事务。
 */
@Tag(name = "admin-ops-event-dead-letters")
@RestController
@RequestMapping("/api/admin/v1/ops/event-dead-letters")
@RequirePermission(Permissions.SYSTEM_JOB)
class EventDeadLetterAdminController {

    /** 落在审计留存策略的 system:job: 前缀下。 */
    static final String ACTION = "system:job:event-requeue";

    private final EventDeadLetterStore deadLetters;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    EventDeadLetterAdminController(EventDeadLetterStore deadLetters, AuditApi audit, TransactionTemplate tx) {
        this.deadLetters = deadLetters;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * @param publishedAt 事件发布时间
     * @param deadAt 被放弃的时间
     * @param attempts 被放弃时的补投次数
     * @param requeuedCount 被手动重投过几次
     * @param requeuedAt 最近一次重投时间；空 = 待处理，非空 = 已放回登记表（重投后又被放弃会回到待处理）
     */
    record EventDeadLetterItem(
            String id,
            String listenerId,
            String eventType,
            Instant publishedAt,
            Instant deadAt,
            int attempts,
            int requeuedCount,
            Instant requeuedAt) {
        static EventDeadLetterItem of(EventDeadLetterStore.DeadLetter d) {
            return new EventDeadLetterItem(
                    d.id(),
                    d.listenerId(),
                    d.eventType(),
                    d.publishedAt(),
                    d.deadAt(),
                    d.attempts(),
                    d.requeuedCount(),
                    d.requeuedAt());
        }
    }

    record EventDeadLetterRequeued(String id) {}

    @Operation(operationId = "opsListEventDeadLetters", summary = "事件死信（补投到上限被放弃的事件，最近被放弃的在前；不含事件正文）")
    @GetMapping
    PageResult<EventDeadLetterItem> list(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return deadLetters.list(new PageQuery(page, size)).map(EventDeadLetterItem::of);
    }

    @Operation(operationId = "opsRequeueEventDeadLetter", summary = "重投一条事件死信（放回事件发布登记、尝试次数清零，补投任务下一轮投出；记审计）")
    @PostMapping("/{id}/requeue")
    EventDeadLetterRequeued requeue(@PathVariable String id, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        tx.executeWithoutResult(s -> {
            switch (deadLetters.requeue(id)) {
                case NOT_FOUND ->
                    throw new BizException(
                            CommonError.COMMON_NOT_FOUND,
                            MessageText.variant(CommonError.COMMON_NOT_FOUND, "system.eventDeadLetterMissing"));
                case ALREADY_REQUEUED ->
                    throw new BizException(
                            CommonError.COMMON_CONFLICT,
                            MessageText.variant(CommonError.COMMON_CONFLICT, "system.eventDeadLetterRequeued"));
                case REQUEUED ->
                    audit.record(new AuditApi.AuditRecordCommand(
                            null,
                            "ADMIN",
                            op,
                            MerchantApi.SELF_SELLER_ID,
                            ACTION,
                            "EVENT_PUBLICATION",
                            id,
                            Map.of(),
                            null,
                            http.getRemoteAddr()));
            }
        });
        return new EventDeadLetterRequeued(id);
    }
}
