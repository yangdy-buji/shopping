package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.ActionRegistry;
import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.infrastructure.ActionRepository;
import com.yuanyuan.agent.infrastructure.ActionRepository.DefRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 动作登记（平台 SPI 计划 N2 步骤 1）：Spring 里所有 {@link AgentAction} bean；启动完成后写入 / 刷新 {@code agt_action_def}（web 与 worker 都会写，
 * 用 ON DUPLICATE KEY）。动作编码重复时启动失败。
 */
@Component
class ActionCatalog implements ActionRegistry {

    private static final Logger log = LoggerFactory.getLogger(ActionCatalog.class);

    private final Map<String, AgentAction<?, ?>> actions = new LinkedHashMap<>();
    private final ActionRepository repo;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    ActionCatalog(List<AgentAction<?, ?>> beans, ActionRepository repo, Clock clock) {
        for (AgentAction<?, ?> a : beans) {
            if (actions.putIfAbsent(a.code(), a) != null) {
                throw new IllegalStateException("duplicate AI action code: " + a.code());
            }
        }
        this.repo = repo;
        this.clock = clock;
    }

    @Override
    public Optional<AgentAction<?, ?>> get(String code) {
        return Optional.ofNullable(code == null ? null : actions.get(code));
    }

    @Override
    public List<ActionDefinition> list() {
        return actions.values().stream().map(ActionCatalog::definition).toList();
    }

    static ActionDefinition definition(AgentAction<?, ?> a) {
        return new ActionDefinition(
                a.code(),
                a.name(),
                rollbackable(a),
                a.externalVisible(),
                a.risk(),
                a.limits().keys());
    }

    /** 可回滚 = 风险四问「收不回」为低（这类动作执行后由 {@link AgentAction#rollbackHandle} 给出句柄）。 */
    static boolean rollbackable(AgentAction<?, ?> a) {
        return !a.risk().irreversible();
    }

    @EventListener(ApplicationReadyEvent.class)
    void register() {
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
        for (AgentAction<?, ?> a : actions.values()) {
            try {
                repo.upsertDef(
                        new DefRow(
                                a.code(),
                                a.name(),
                                rollbackable(a),
                                a.externalVisible(),
                                a.risk().irreversible(),
                                a.risk().money(),
                                a.risk().buyerVisible(),
                                a.risk().legal(),
                                json.writeValueAsString(a.limits().keys())),
                        now);
            } catch (RuntimeException e) {
                // 登记表只供后台展示与报表，写失败不影响网关（动作以代码为准）
                log.warn("failed to register AI action {}: {}", a.code(), e.toString());
            }
        }
    }
}
