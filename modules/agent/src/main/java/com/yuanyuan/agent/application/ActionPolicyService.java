package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.api.ActionPolicyAdminApi;
import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.domain.ActionPolicyResolver;
import com.yuanyuan.agent.domain.ActionPolicyResolver.Policy;
import com.yuanyuan.agent.domain.ActionPolicyResolver.Resolved;
import com.yuanyuan.agent.domain.LimitCheck;
import com.yuanyuan.agent.infrastructure.ActionRepository;
import com.yuanyuan.agent.infrastructure.ActionRepository.PolicyRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.spi.BizIdentity;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 动作级别与限额（平台 SPI 计划 N2 步骤 2、5）：读写 {@code agt_action_policy}，沿业务身份树解析生效策略（{@link ActionPolicyResolver}，整条继承）。
 */
@Service
class ActionPolicyService implements ActionPolicyAdminApi {

    private static final TypeReference<TreeMap<String, BigDecimal>> LIMITS = new TypeReference<>() {};

    private final ActionRepository repo;
    private final ActionSupport support;
    private final BizIdentityApi identities;
    private final IdGenerator ids;
    private final JsonMapper json = JsonMapper.builder().build();

    ActionPolicyService(ActionRepository repo, ActionSupport support, BizIdentityApi identities, IdGenerator ids) {
        this.repo = repo;
        this.support = support;
        this.identities = identities;
        this.ids = ids;
    }

    /** 动作在某业务身份上的生效策略。 */
    Resolved resolve(String actionCode, BizIdentity identity) {
        return ActionPolicyResolver.resolve(identity, configured(actionCode));
    }

    private Map<String, Policy> configured(String actionCode) {
        Map<String, Policy> out = new LinkedHashMap<>();
        repo.policies(actionCode).forEach((biz, row) -> out.put(biz, policy(row)));
        return out;
    }

    private Policy policy(PolicyRow row) {
        return new Policy(ActionLevel.valueOf(row.level()), limits(row.limitsJson()), row.shadow());
    }

    Map<String, BigDecimal> limits(String limitsJson) {
        if (limitsJson == null || limitsJson.isBlank()) {
            return Map.of();
        }
        return json.readValue(limitsJson, LIMITS);
    }

    @Override
    public Map<String, BigDecimal> effectiveLimits(String actionCode, String bizCode) {
        return resolve(actionCode, BizIdentity.of(bizCode)).policy().limits();
    }

    @Override
    public List<PolicyNodeView> tree(String actionCode) {
        support.action(actionCode);
        Map<String, PolicyRow> rows = repo.policies(actionCode);
        Map<String, Policy> configured = new LinkedHashMap<>();
        rows.forEach((biz, row) -> configured.put(biz, policy(row)));
        return identities.list().stream()
                .map(v -> node(v, rows.get(v.code()), configured))
                .toList();
    }

    private PolicyNodeView node(BizIdentityView v, PolicyRow own, Map<String, Policy> configured) {
        Resolved r = ActionPolicyResolver.resolve(BizIdentity.of(v.code()), configured);
        OwnPolicy o = own == null
                ? null
                : new OwnPolicy(
                        ActionLevel.valueOf(own.level()),
                        limits(own.limitsJson()),
                        own.shadow(),
                        own.changedBy(),
                        own.changedAt() == null ? null : own.changedAt().toInstant(ZoneOffset.UTC),
                        own.version());
        return new PolicyNodeView(
                v.code(),
                v.name(),
                v.parentCode(),
                v.status(),
                o,
                r.level(),
                new TreeMap<>(r.policy().limits()),
                r.policy().shadow(),
                r.source());
    }

    @Override
    @Transactional
    public PolicyChange set(SetPolicyCommand cmd) {
        AgentAction<Object, Object> action = support.action(cmd.actionCode());
        if (cmd.level() == null || cmd.bizCode() == null || !identities.exists(cmd.bizCode())) {
            throw new BizException(AgentError.AGT_POLICY_INVALID);
        }
        Map<String, BigDecimal> limits = cmd.limits() == null ? Map.of() : cmd.limits();
        if (LimitCheck.invalidKey(action.limits(), limits).isPresent()) {
            throw new BizException(AgentError.AGT_POLICY_INVALID);
        }
        String limitsJson = json.writeValueAsString(new TreeMap<>(limits));
        LocalDateTime now = support.now();
        PolicyRow before = repo.policies(cmd.actionCode()).get(cmd.bizCode());
        if (cmd.expectedVersion() == null) {
            if (before != null) {
                throw new BizException(AgentError.AGT_POLICY_VERSION_CONFLICT);
            }
            try {
                repo.insertPolicy(
                        new PolicyRow(
                                ids.nextId(),
                                cmd.actionCode(),
                                cmd.bizCode(),
                                cmd.level().name(),
                                limitsJson,
                                cmd.shadow(),
                                cmd.operatorId(),
                                now,
                                0),
                        now);
            } catch (DuplicateKeyException e) {
                throw new BizException(AgentError.AGT_POLICY_VERSION_CONFLICT);
            }
            return new PolicyChange(
                    cmd.actionCode(), null, new PolicyValue(cmd.level(), limits, cmd.shadow(), 0), cmd.bizCode());
        }
        if (before == null
                || repo.updatePolicy(
                                cmd.actionCode(),
                                cmd.bizCode(),
                                cmd.level().name(),
                                limitsJson,
                                cmd.shadow(),
                                cmd.operatorId(),
                                cmd.expectedVersion(),
                                now)
                        == 0) {
            throw new BizException(AgentError.AGT_POLICY_VERSION_CONFLICT);
        }
        return new PolicyChange(
                cmd.actionCode(),
                value(before),
                new PolicyValue(cmd.level(), limits, cmd.shadow(), cmd.expectedVersion() + 1),
                cmd.bizCode());
    }

    @Override
    @Transactional
    public PolicyChange remove(String actionCode, String bizCode, int expectedVersion, long operatorId) {
        support.action(actionCode);
        PolicyRow before = repo.policies(actionCode).get(bizCode);
        if (before == null || repo.deletePolicy(actionCode, bizCode, expectedVersion) == 0) {
            throw new BizException(AgentError.AGT_POLICY_VERSION_CONFLICT);
        }
        return new PolicyChange(actionCode, value(before), null, bizCode);
    }

    private PolicyValue value(PolicyRow row) {
        return new PolicyValue(ActionLevel.valueOf(row.level()), limits(row.limitsJson()), row.shadow(), row.version());
    }
}
