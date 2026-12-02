package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.infrastructure.ActionRepository;
import com.yuanyuan.agent.infrastructure.ActionRepository.RunRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.agent.ActionExecuted;
import com.yuanyuan.events.agent.InboxItemCreated;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** 动作网关与收件箱共用：开关、时间、JSON、按记录执行一个动作、发事件。 */
@Component
class ActionSupport {

    static final String FLAG_GATEWAY = "agent.gateway";
    static final String FLAG_SUGGEST_ONLY = "agent.suggest-only";
    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    static final String FLAG_KILL_SWITCH = com.yuanyuan.agent.domain.ActionLevels.KILL_SWITCH;
    static final String FLAG_TAINTED = com.yuanyuan.agent.domain.ActionLevels.TAINTED;
    static final String FLAG_OVER_LIMIT = "OVER_LIMIT";
    static final String FLAG_SHADOW = "SHADOW";
    static final String FLAG_EXECUTION_FAILED = "EXECUTION_FAILED";

    private final ActionCatalog catalog;
    private final ActionRepository repo;
    private final FeatureFlags flags;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final JsonMapper json = JsonMapper.builder().build();

    ActionSupport(
            ActionCatalog catalog,
            ActionRepository repo,
            FeatureFlags flags,
            Clock clock,
            ApplicationEventPublisher events) {
        this.catalog = catalog;
        this.repo = repo;
        this.flags = flags;
        this.clock = clock;
        this.events = events;
    }

    boolean gatewayOn() {
        return flags.isOn(FLAG_GATEWAY);
    }

    boolean suggestOnly() {
        return flags.isOn(FLAG_SUGGEST_ONLY);
    }

    LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
    }

    Instant instant() {
        return clock.instant();
    }

    LocalDate businessDay() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    @SuppressWarnings("unchecked")
    AgentAction<Object, Object> action(String code) {
        return (AgentAction<Object, Object>)
                catalog.get(code).orElseThrow(() -> new BizException(AgentError.AGT_ACTION_NOT_FOUND));
    }

    /** 解析动作输入；不是合法 JSON 或类型不符返回空。 */
    Optional<Object> parse(AgentAction<Object, Object> action, String inputJson) {
        if (inputJson == null || inputJson.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(json.readValue(inputJson, action.inputType()));
        } catch (JacksonException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    String write(Object value) {
        return value == null ? null : json.writeValueAsString(value);
    }

    /** 规范化成紧凑 JSON（存库与比较用）；不是合法 JSON 时存成 JSON 字符串（列是 JSON 类型，原文照样留档）。 */
    String normalize(String inputJson) {
        try {
            return json.writeValueAsString(json.readTree(inputJson));
        } catch (JacksonException e) {
            return json.writeValueAsString(inputJson);
        }
    }

    @SuppressWarnings("unchecked")
    Map<String, String> readStringMap(String jsonText) {
        return jsonText == null ? Map.of() : json.readValue(jsonText, Map.class);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> readObjectMap(String jsonText) {
        return jsonText == null ? Map.of() : json.readValue(jsonText, Map.class);
    }

    static Set<String> flags(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        return new LinkedHashSet<>(Arrays.asList(csv.split(",")));
    }

    static String csv(Set<String> flags) {
        return String.join(",", flags);
    }

    static String execKey(long runId) {
        return "agent:" + runId + ":exec";
    }

    static String rollbackKey(long runId) {
        return "agent:" + runId + ":rollback";
    }

    /** 执行结果（JSON）与回滚句柄（JSON，不可回滚为空）。 */
    record Executed(String resultJson, String rollbackHandleJson) {}

    /** 按记录执行一个动作（在调用方事务里）。 */
    Executed execute(AgentAction<Object, Object> action, Object input, long runId, long operatorId) {
        Object out = action.execute(input, execKey(runId), operatorId);
        Optional<RollbackHandle> handle = action.rollbackHandle(out);
        return new Executed(write(out), handle.map(h -> write(h.data())).orElse(null));
    }

    void published(RunRow run, String level, boolean auto, long operatorId) {
        events.publishEvent(new ActionExecuted(
                UUID.randomUUID().toString(),
                String.valueOf(run.id()),
                instant(),
                run.actionCode(),
                level,
                auto,
                run.target(),
                operatorId,
                run.bizCode()));
    }

    void inboxCreated(long itemId, long runId, String actionCode, String type, String flagsCsv, String bizCode) {
        events.publishEvent(new InboxItemCreated(
                UUID.randomUUID().toString(),
                String.valueOf(itemId),
                instant(),
                runId,
                actionCode,
                type,
                flagsCsv,
                bizCode));
    }

    void publish(Object event) {
        events.publishEvent(event);
    }

    ActionRepository repo() {
        return repo;
    }

    static final List<String> DECIDABLE = List.of("PENDING", "SHADOWED");
}
