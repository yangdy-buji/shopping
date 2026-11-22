package com.yuanyuan.web.admin.agent;

import com.yuanyuan.agent.api.ActionRegistry;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.InboxFilter;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.agent.api.RejectReason;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台「待我处理」（平台 SPI 计划 N2 步骤 5，设计变更 platform-spi #520–#539）：AI 准备好的动作逐条或批量批准、修改后批准、驳回（选原因），
 * 已生效的动作一键撤销。每个操作与审计同一事务（agent:inbox）。
 */
@Tag(name = "admin-agent-inbox")
@RestController
@RequestMapping("/api/admin/v1/agent/inbox")
class InboxAdminController {

    private final InboxApi inbox;
    private final ActionRegistry registry;
    private final AgentAudit audit;
    private final TransactionTemplate tx;

    InboxAdminController(InboxApi inbox, ActionRegistry registry, AgentAudit audit, TransactionTemplate tx) {
        this.inbox = inbox;
        this.registry = registry;
        this.audit = audit;
        this.tx = tx;
    }

    /** 收件箱筛选用的动作（编码与名称）。 */
    record AgentInboxActionOption(String code, String name) {}

    @Operation(operationId = "agentInboxActions", summary = "收件箱按动作筛选的选项（已登记的动作编码与名称）")
    @GetMapping("/actions")
    @RequirePermission(Permissions.AGENT_INBOX)
    List<AgentInboxActionOption> actions() {
        return registry.list().stream()
                .map(d -> new AgentInboxActionOption(d.code(), d.name()))
                .sorted(java.util.Comparator.comparing(AgentInboxActionOption::code))
                .toList();
    }

    /** @param items 新的在前 */
    record AgentInboxPage(List<InboxItemView> items, long total, int page, int size) {}

    /** @param inputJson 修改后的动作输入（JSON 对象） */
    record AgentApproveEditRequest(String inputJson) {}

    /** @param reason WRONG / NOT_NOW / POLICY / OTHER */
    record AgentRejectRequest(RejectReason reason, String note) {}

    record AgentBatchApproveRequest(List<Long> itemIds) {}

    /**
     * @param errorCode 失败时的错误码
     * @param errors 再校验不通过的原因码（AGT_ACTION_INVALID_INPUT 时，如 case.closed），其余为空（AI1）
     */
    record AgentBatchApproveItem(long itemId, boolean ok, String errorCode, List<String> errors) {}

    @Operation(
            operationId = "agentInboxList",
            summary = "收件箱（status：PENDING / APPROVED / REJECTED / NOTICE；type：SUGGESTION / PREPARED / EXECUTED；"
                    + "source：AI 角色如 cs，或 ROLE:<角色> / USER:<员工 id>）")
    @GetMapping
    @RequirePermission(Permissions.AGENT_INBOX)
    AgentInboxPage list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String actionCode,
            @RequestParam(required = false) String source,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<InboxItemView> r = inbox.list(
                new InboxFilter(status, type, actionCode, source),
                new PageQuery(page, Math.min(size, PageQuery.MAX_SIZE)));
        return new AgentInboxPage(r.items(), r.total(), r.page(), r.size());
    }

    @Operation(operationId = "agentInboxGet", summary = "收件箱条目详情")
    @GetMapping("/{id}")
    @RequirePermission(Permissions.AGENT_INBOX)
    InboxItemView get(@PathVariable long id) {
        return inbox.get(id);
    }

    @Operation(operationId = "agentInboxApprove", summary = "批准并执行（再校验一次；只建议的条目不能批准）")
    @PostMapping("/{id}/approve")
    @RequirePermission(Permissions.AGENT_INBOX)
    InboxItemView approve(@PathVariable long id, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return tx.execute(s -> {
            InboxItemView v = inbox.approve(id, op);
            audit.record(http, op, AgentAudit.INBOX_APPROVE, "AGENT_INBOX", String.valueOf(id), detail(v), null);
            return v;
        });
    }

    @Operation(operationId = "agentInboxApproveWithEdit", summary = "修改后批准（以修改后的输入重新校验并执行）")
    @PostMapping("/{id}/approve-with-edit")
    @RequirePermission(Permissions.AGENT_INBOX)
    InboxItemView approveWithEdit(
            @PathVariable long id, @RequestBody AgentApproveEditRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return tx.execute(s -> {
            InboxItemView v = inbox.approveWithEdit(id, req == null ? null : req.inputJson(), op);
            audit.record(http, op, AgentAudit.INBOX_APPROVE_EDIT, "AGENT_INBOX", String.valueOf(id), detail(v), null);
            return v;
        });
    }

    @Operation(operationId = "agentInboxReject", summary = "驳回（只建议的条目也用它忽略）")
    @PostMapping("/{id}/reject")
    @RequirePermission(Permissions.AGENT_INBOX)
    InboxItemView reject(
            @PathVariable long id, @RequestBody(required = false) AgentRejectRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        RejectReason reason = req == null ? null : req.reason();
        String note = req == null ? null : req.note();
        return tx.execute(s -> {
            InboxItemView v = inbox.reject(id, reason, note, op);
            Map<String, Object> d = detail(v);
            d.put("reason", v.rejectReason());
            audit.record(http, op, AgentAudit.INBOX_REJECT, "AGENT_INBOX", String.valueOf(id), d, note);
            return v;
        });
    }

    @Operation(operationId = "agentInboxBatchApprove", summary = "批量批准（逐条执行，互不影响，失败的带错误码）")
    @PostMapping("/batch-approve")
    @RequirePermission(Permissions.AGENT_INBOX)
    List<AgentBatchApproveItem> batchApprove(@RequestBody AgentBatchApproveRequest req, HttpServletRequest http) {
        List<AgentBatchApproveItem> out = new ArrayList<>();
        for (Long id : req == null || req.itemIds() == null ? List.<Long>of() : req.itemIds()) {
            try {
                approve(id, http);
                out.add(new AgentBatchApproveItem(id, true, null, List.of()));
            } catch (com.yuanyuan.common.BizException e) {
                out.add(new AgentBatchApproveItem(id, false, e.code(), errors(e)));
            }
        }
        return out;
    }

    @Operation(operationId = "agentRunRollback", summary = "撤销已生效的动作（对象之后又被改过时拒绝）")
    @PostMapping("/runs/{runId}/rollback")
    @RequirePermission(Permissions.AGENT_INBOX)
    InboxItemView rollback(@PathVariable long runId, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return tx.execute(s -> {
            InboxItemView v = inbox.rollback(runId, op);
            audit.record(http, op, AgentAudit.RUN_ROLLBACK, "AGENT_RUN", String.valueOf(runId), detail(v), null);
            return v;
        });
    }

    /** 再校验不通过的原因码（details.errors，逗号分隔）。 */
    static List<String> errors(com.yuanyuan.common.BizException e) {
        Object v = e.details() == null ? null : e.details().get("errors");
        return v == null || v.toString().isBlank()
                ? List.of()
                : List.of(v.toString().split(","));
    }

    /** 审计明细：动作、对象、业务身份、级别与标记（不放输入原文）。 */
    static Map<String, Object> detail(InboxItemView v) {
        Map<String, Object> d = new LinkedHashMap<>();
        if (v == null) {
            return d;
        }
        d.put("runId", v.runId());
        d.put("actionCode", v.actionCode());
        d.put("bizCode", v.bizCode());
        d.put("target", v.target());
        d.put("level", v.level().name());
        d.put("flags", String.join(",", v.flags()));
        d.put("runStatus", v.runStatus());
        return d;
    }
}
