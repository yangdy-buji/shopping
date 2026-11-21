package com.yuanyuan.web.admin.agent;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.api.ActionPolicyAdminApi;
import com.yuanyuan.agent.api.ActionPolicyAdminApi.PolicyChange;
import com.yuanyuan.agent.api.ActionPolicyAdminApi.PolicyNodeView;
import com.yuanyuan.agent.api.ActionPolicyAdminApi.PolicyValue;
import com.yuanyuan.agent.api.ActionRegistry;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.config.api.ConfigAdminApi.FeatureFlagView;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台「平台配置 → 自动化级别」（平台 SPI 计划 N2 步骤 5，设计变更 platform-spi #520–#539）：按动作 × 业务身份树显示生效级别与继承来源，
 * 编辑写策略表；总开关（feature_flag {@code agent.suggest-only}，打开后所有动作只建议）；人在后台手动提交一个动作（验证配置、走同一个网关）。
 * 全部需要 agent:policy（敏感，预置角色只有管理员），变更与审计同一事务。
 */
@Tag(name = "admin-agent-policy")
@RestController
@RequestMapping("/api/admin/v1/agent/policies")
class ActionPolicyAdminController {

    static final String FLAG_GATEWAY = "agent.gateway";
    static final String FLAG_SUGGEST_ONLY = "agent.suggest-only";

    private final ActionPolicyAdminApi policies;
    private final ActionRegistry registry;
    private final ActionGatewayApi gateway;
    private final ConfigAdminApi config;
    private final AgentAudit audit;
    private final TransactionTemplate tx;

    ActionPolicyAdminController(
            ActionPolicyAdminApi policies,
            ActionRegistry registry,
            ActionGatewayApi gateway,
            ConfigAdminApi config,
            AgentAudit audit,
            TransactionTemplate tx) {
        this.policies = policies;
        this.registry = registry;
        this.gateway = gateway;
        this.config = config;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * @param risks 风险四问里为高的项（irreversible / money / buyerVisible / legal）：有任何一项时起始级别建议不超过 L1
     * @param limitKeys 限额键 → 类型
     */
    record AgentActionItem(
            String code,
            String name,
            boolean rollbackable,
            boolean externalVisible,
            List<String> risks,
            Map<String, LimitKind> limitKeys) {}

    /** @param version 修改时为列表返回的版本，新增为空 */
    record AgentPolicyRequest(
            String actionCode,
            String bizCode,
            ActionLevel level,
            Map<String, BigDecimal> limits,
            boolean shadow,
            Integer version,
            String reason) {}

    record AgentPolicyRemoveRequest(String actionCode, String bizCode, int version, String reason) {}

    /** @param suggestOnlyVersion 总开关的版本（切换时带上） */
    record AgentSwitches(boolean gatewayOn, boolean suggestOnly, int suggestOnlyVersion) {}

    /** @param confirm 打开或关闭总开关的二次确认，须为 true */
    record AgentSuggestOnlyRequest(boolean enabled, int version, boolean confirm, String reason) {}

    /**
     * @param inputJson 动作输入（JSON 对象）
     * @param evidence 依据（可空）
     */
    record AgentSubmitRequest(String actionCode, String bizCode, String inputJson, String evidence) {}

    @Operation(operationId = "agentListActions", summary = "已登记的动作（名称、可否回滚、风险四问、限额键）")
    @GetMapping("/actions")
    @RequirePermission(Permissions.AGENT_POLICY)
    List<AgentActionItem> actions() {
        return registry.list().stream()
                .map(d -> new AgentActionItem(
                        d.code(), d.name(), d.rollbackable(), d.externalVisible(), risks(d.risk()), d.limitKeys()))
                .toList();
    }

    static List<String> risks(com.yuanyuan.agent.api.RiskProfile r) {
        List<String> out = new java.util.ArrayList<>();
        if (r.irreversible()) {
            out.add("irreversible");
        }
        if (r.money()) {
            out.add("money");
        }
        if (r.buyerVisible()) {
            out.add("buyerVisible");
        }
        if (r.legal()) {
            out.add("legal");
        }
        return out;
    }

    @Operation(operationId = "agentPolicyTree", summary = "某动作在业务身份树上的本身配置与生效策略（继承来源）")
    @GetMapping
    @RequirePermission(Permissions.AGENT_POLICY)
    List<PolicyNodeView> tree(@RequestParam String actionCode) {
        return policies.tree(actionCode);
    }

    @Operation(operationId = "agentPolicySet", summary = "新增或修改一个身份上的级别、限额与影子模式（version 为空表示新增）")
    @PutMapping
    @RequirePermission(Permissions.AGENT_POLICY)
    PolicyChange set(@RequestBody AgentPolicyRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return tx.execute(s -> {
            PolicyChange c = policies.set(new ActionPolicyAdminApi.SetPolicyCommand(
                    req.actionCode(), req.bizCode(), req.level(), req.limits(), req.shadow(), req.version(), op));
            audit.record(http, op, AgentAudit.POLICY_SET, "AGENT_POLICY", target(c), detail(c), req.reason());
            return c;
        });
    }

    @Operation(operationId = "agentPolicyRemove", summary = "删除一个身份上的策略（改为继承父身份）")
    @PostMapping("/remove")
    @RequirePermission(Permissions.AGENT_POLICY)
    PolicyChange remove(@RequestBody AgentPolicyRemoveRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return tx.execute(s -> {
            PolicyChange c = policies.remove(req.actionCode(), req.bizCode(), req.version(), op);
            audit.record(http, op, AgentAudit.POLICY_REMOVE, "AGENT_POLICY", target(c), detail(c), req.reason());
            return c;
        });
    }

    @Operation(operationId = "agentSwitches", summary = "动作网关开关与总开关（只建议）的当前状态")
    @GetMapping("/switches")
    @RequirePermission(Permissions.AGENT_POLICY)
    AgentSwitches switches() {
        Map<String, FeatureFlagView> flags = new LinkedHashMap<>();
        config.listFlags().forEach(f -> flags.put(f.key(), f));
        FeatureFlagView gw = flags.get(FLAG_GATEWAY);
        FeatureFlagView so = flags.get(FLAG_SUGGEST_ONLY);
        return new AgentSwitches(gw != null && gw.enabled(), so != null && so.enabled(), so == null ? 0 : so.version());
    }

    @Operation(operationId = "agentSetSuggestOnly", summary = "总开关：打开后所有动作只建议、不执行（须二次确认）")
    @PostMapping("/suggest-only")
    @RequirePermission(Permissions.AGENT_POLICY)
    AgentSwitches setSuggestOnly(@RequestBody AgentSuggestOnlyRequest req, HttpServletRequest http) {
        if (req == null || !req.confirm()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.agentSuggestOnlyConfirm"));
        }
        long op = Auth.admin(http).accountId();
        tx.execute(s -> {
            ConfigAdminApi.ConfigChange c = config.updateFlag(
                    new ConfigAdminApi.UpdateFlagCommand(FLAG_SUGGEST_ONLY, req.enabled(), null, req.version(), op));
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("before", c.oldValue());
            d.put("after", c.newValue());
            audit.record(
                    http,
                    op,
                    req.enabled() ? AgentAudit.SUGGEST_ONLY_ON : AgentAudit.SUGGEST_ONLY_OFF,
                    "FEATURE_FLAG",
                    FLAG_SUGGEST_ONLY,
                    d,
                    req.reason());
            return c;
        });
        return switches();
    }

    @Operation(operationId = "agentSubmitAction", summary = "人在后台手动提交一个动作（走同一个动作网关：级别、限额、收件箱；Idempotency-Key 防重复）")
    @PostMapping("/submit")
    @RequirePermission(Permissions.AGENT_POLICY)
    ActionSubmitResult submit(
            @RequestBody AgentSubmitRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (req == null || req.bizCode() == null || !com.yuanyuan.spi.BizIdentity.isValid(req.bizCode())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String key = "admin:" + op + ":"
                + (idempotencyKey == null || idempotencyKey.isBlank()
                        ? java.util.UUID.randomUUID()
                        : idempotencyKey.strip());
        // 网关自己管事务（自动执行失败要先回滚再改走收件箱），不能包在外层事务里；审计在提交之后单独记
        ActionSubmitResult r = gateway.submit(new ActionRequest(
                req.actionCode(),
                BizContext.of(req.bizCode()),
                req.inputJson(),
                "USER:" + op,
                req.evidence(),
                null,
                key,
                false));
        return tx.execute(s -> {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("actionCode", req.actionCode());
            d.put("bizCode", req.bizCode());
            d.put("status", r.status());
            d.put("level", r.level().name());
            d.put("flags", String.join(",", r.flags()));
            audit.record(http, op, AgentAudit.ACTION_SUBMIT, "AGENT_RUN", String.valueOf(r.runId()), d, null);
            return r;
        });
    }

    private static String target(PolicyChange c) {
        return c.actionCode() + "@" + c.bizCode();
    }

    private static Map<String, Object> detail(PolicyChange c) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("before", describe(c.before()));
        d.put("after", describe(c.after()));
        return d;
    }

    private static String describe(PolicyValue v) {
        if (v == null) {
            return null;
        }
        return v.level() + " limits=" + new java.util.TreeMap<>(v.limits()) + " shadow=" + v.shadow();
    }
}
