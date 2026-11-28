package com.yuanyuan.web.admin.agent;

import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.PatrolApi;
import com.yuanyuan.agent.api.PatrolApi.PatrolRuleView;
import com.yuanyuan.agent.api.PatrolApi.PatrolRun;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 主动巡检（平台 SPI 计划 AI1 第二批，设计变更 platform-spi #584 起）：规则与开关、手动跑一轮、把巡检建议转为对应动作。巡检发现本身是收件箱里
 * 动作 {@code patrol.finding} 的条目（「待我处理 → 巡检发现」）。看规则与转为动作要 agent:inbox-all（巡检不属客服类，只有 agent:inbox 的客服看不到，变更 5-#795）；
 * 改开关与手动执行要 agent:policy。写操作记审计。
 */
@Tag(name = "admin-agent-patrol")
@RestController
@RequestMapping("/api/admin/v1/agent/patrol")
class PatrolAdminController {

    private final PatrolApi patrol;
    private final AgentAudit audit;
    private final TransactionTemplate tx;

    PatrolAdminController(PatrolApi patrol, AgentAudit audit, TransactionTemplate tx) {
        this.patrol = patrol;
        this.audit = audit;
        this.tx = tx;
    }

    record AgentPatrolRuleRequest(boolean enabled) {}

    @Operation(operationId = "agentPatrolRules", summary = "巡检规则与开关（没配置过的按启用）")
    @GetMapping("/rules")
    @RequirePermission(Permissions.AGENT_INBOX_ALL)
    List<PatrolRuleView> rules() {
        return patrol.rules();
    }

    @Operation(operationId = "agentPatrolSetRule", summary = "启用或停用一条巡检规则")
    @PutMapping("/rules/{code}")
    @RequirePermission(Permissions.AGENT_POLICY)
    PatrolRuleView setRule(
            @PathVariable String code, @RequestBody AgentPatrolRuleRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return tx.execute(s -> {
            PatrolRuleView v = patrol.setRuleEnabled(code, req != null && req.enabled(), op);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("enabled", v.enabled());
            audit.record(http, op, AgentAudit.PATROL_RULE, "AGENT_PATROL_RULE", code, d, null);
            return v;
        });
    }

    @Operation(operationId = "agentPatrolRun", summary = "立刻跑一轮巡检（开关 agent.patrol 关闭时不跑）")
    @PostMapping("/run")
    @RequirePermission(Permissions.AGENT_POLICY)
    PatrolRun run(HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        // 巡检会调 AI 写摘要：不在数据库事务里跑，审计另记
        PatrolRun r = patrol.runNow();
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("ran", r.ran());
        d.put("findings", r.findings());
        d.put("submitted", r.submitted());
        tx.executeWithoutResult(s -> audit.record(http, op, AgentAudit.PATROL_RUN, "AGENT_PATROL", "run", d, null));
        return r;
    }

    @Operation(operationId = "agentPatrolConvert", summary = "把巡检建议转为对应动作（以预填输入提交建议动作，建议本身标为已处理）")
    @PostMapping("/findings/{itemId}/convert")
    @RequirePermission(Permissions.AGENT_INBOX_ALL)
    ActionSubmitResult convert(@PathVariable long itemId, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return tx.execute(s -> {
            ActionSubmitResult r = patrol.convert(itemId, op);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("runId", r.runId());
            d.put("status", r.status());
            d.put("inboxItemId", r.inboxItemId());
            audit.record(http, op, AgentAudit.PATROL_CONVERT, "AGENT_INBOX", String.valueOf(itemId), d, null);
            return r;
        });
    }
}
