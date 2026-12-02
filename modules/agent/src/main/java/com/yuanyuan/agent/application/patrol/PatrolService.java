package com.yuanyuan.agent.application.patrol;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.agent.api.PatrolApi;
import com.yuanyuan.agent.api.RejectReason;
import com.yuanyuan.agent.application.skills.SkillRunner;
import com.yuanyuan.agent.application.skills.TriggerSubmitter;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.domain.PatrolFinding;
import com.yuanyuan.agent.domain.SkillOutputCheck.Facts;
import com.yuanyuan.agent.infrastructure.PatrolRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.spi.BizContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 主动巡检（平台 SPI 计划 AI1 第二批步骤 5，platform-spi #584–#587）：开关 {@code agent.patrol}（默认关）与动作网关都打开时，逐条跑已启用的
 * {@link PatrolRule}（规则出错只跳过它）；每条发现：同一规则同一对象 7 天内报过的跳过 → 开关 {@code agent.triggers} +
 * {@code agent.trigger.patrol-summarize} 打开时让 AI 写一句话摘要（只能用发现里的数字，AI 不可用时没有摘要，规则结果照常）→ 提交 {@code patrol.finding}
 * （来源 ROLE:ops，L0 → 收件箱 SUGGESTION，幂等键 {@code patrol:<规则>:<对象>:<业务日>}）→ 记录报告时间。指标 {@code shop.agent.patrol{rule, outcome}}。
 */
@Service
class PatrolService implements PatrolApi {

    static final String FLAG = "agent.patrol";
    static final Duration DEDUP = Duration.ofDays(7);
    static final ZoneId ZONE = SiteContext.businessZone();

    private static final Logger log = LoggerFactory.getLogger(PatrolService.class);

    private final List<PatrolRule> rules;
    private final PatrolRepository repo;
    private final ActionGatewayApi gateway;
    private final InboxApi inbox;
    private final SkillRunner runner;
    private final FeatureFlags flags;
    private final Clock clock;
    private final MeterRegistry meters;
    private final JsonMapper json = JsonMapper.builder().build();

    PatrolService(
            List<PatrolRule> rules,
            PatrolRepository repo,
            ActionGatewayApi gateway,
            InboxApi inbox,
            SkillRunner runner,
            FeatureFlags flags,
            Clock clock,
            MeterRegistry meters) {
        this.rules = rules.stream()
                .sorted(java.util.Comparator.comparing(PatrolRule::code))
                .toList();
        this.repo = repo;
        this.gateway = gateway;
        this.inbox = inbox;
        this.runner = runner;
        this.flags = flags;
        this.clock = clock;
        this.meters = meters;
    }

    @Override
    public List<PatrolRuleView> rules() {
        Map<String, Boolean> switches = repo.ruleSwitches();
        return rules.stream()
                .map(r -> new PatrolRuleView(r.code(), r.name(), r.family(), switches.getOrDefault(r.code(), true)))
                .toList();
    }

    @Override
    public PatrolRuleView setRuleEnabled(String ruleCode, boolean enabled, long operatorId) {
        PatrolRule rule = rules.stream()
                .filter(r -> r.code().equals(ruleCode))
                .findFirst()
                .orElseThrow(() -> new BizException(AgentError.AGT_PATROL_RULE_NOT_FOUND));
        repo.setRule(rule.code(), enabled, operatorId, now());
        return new PatrolRuleView(rule.code(), rule.name(), rule.family(), enabled);
    }

    @Override
    public PatrolRun runNow() {
        if (!flags.isOn(FLAG) || !gateway.enabled()) {
            return new PatrolRun(false, 0, 0, List.of());
        }
        Map<String, Boolean> switches = repo.ruleSwitches();
        BizContext biz = TriggerSubmitter.biz(null);
        LocalDate day = LocalDate.now(clock.withZone(ZONE));
        int found = 0;
        int submitted = 0;
        List<String> failed = new ArrayList<>();
        for (PatrolRule rule : rules) {
            if (!switches.getOrDefault(rule.code(), true)) {
                continue;
            }
            List<PatrolFinding> findings;
            try {
                findings = rule.find(clock.instant());
            } catch (RuntimeException e) {
                failed.add(rule.code());
                count(rule.code(), "error");
                log.warn("patrol rule {} failed: {}", rule.code(), e.toString());
                continue;
            }
            found += findings.size();
            for (PatrolFinding f : findings) {
                Optional<LocalDateTime> last = repo.lastReported(f.rule(), f.target());
                if (last.isPresent() && last.get().isAfter(now().minus(DEDUP))) {
                    count(rule.code(), "duplicate");
                    continue;
                }
                if (submit(f, biz, day)) {
                    submitted++;
                }
            }
        }
        log.info("patrol ran: findings={}, submitted={}, failedRules={}", found, submitted, failed);
        return new PatrolRun(true, found, submitted, failed);
    }

    private boolean submit(PatrolFinding f, BizContext biz, LocalDate day) {
        String summary = summarize(f, biz);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("rule", f.rule());
        input.put("target", f.target());
        input.put("title", f.title());
        input.put("facts", f.facts());
        input.put("summary", summary);
        input.put("suggestedAction", f.suggestedAction());
        input.put("suggestedInput", f.suggestedInput());
        try {
            ActionSubmitResult r = gateway.submit(new ActionRequest(
                    "patrol.finding",
                    biz,
                    json.writeValueAsString(input),
                    "ROLE:ops",
                    summary == null ? f.title() : summary,
                    null,
                    "patrol:" + f.rule() + ":" + f.target() + ":" + day,
                    false));
            repo.reported(f.rule(), f.target(), r.runId(), now());
            count(f.rule(), r.duplicate() ? "duplicate" : "submitted");
            return !r.duplicate() && r.inboxItemId() != null;
        } catch (BizException e) {
            count(f.rule(), "submit_" + e.code().toLowerCase());
            log.info("patrol finding {} {} not submitted: {}", f.rule(), f.target(), e.code());
            return false;
        }
    }

    /** AI 一句话摘要；技能关闭、AI 不可用或输出不合法时为空。 */
    private String summarize(PatrolFinding f, BizContext biz) {
        AgentSkill skill = AgentSkill.PATROL_SUMMARIZE;
        if (!runner.enabled(skill)) {
            return null;
        }
        StringBuilder facts = new StringBuilder();
        f.facts().forEach((k, v) -> facts.append(k).append(": ").append(v).append('\n'));
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("check", f.title());
        vars.put("target", f.target());
        vars.put("facts", facts.toString().strip());
        List<String> numbers = new ArrayList<>(f.facts().values());
        numbers.add(f.target());
        numbers.add(f.title());
        return runner.run(skill, biz, vars, Facts.of(java.util.Set.of(), numbers))
                .map(o -> o.result().text("summary").strip())
                .filter(s -> !s.isEmpty())
                .orElse(null);
    }

    @Override
    public ActionSubmitResult convert(long inboxItemId, long operatorId) {
        InboxItemView item = inbox.get(inboxItemId);
        if (!"patrol.finding".equals(item.actionCode()) || !"PENDING".equals(item.status())) {
            throw new BizException(AgentError.AGT_INBOX_ALREADY_DECIDED);
        }
        JsonNode in = json.readTree(item.inputJson());
        String action = in.path("suggestedAction").asString("");
        JsonNode suggested = in.path("suggestedInput");
        if (action.isBlank() || !suggested.isObject()) {
            throw new BizException(AgentError.AGT_PATROL_NO_SUGGESTED_ACTION);
        }
        ActionSubmitResult r = gateway.submit(new ActionRequest(
                action,
                BizContext.of(item.bizCode()),
                json.writeValueAsString(suggested),
                "USER:" + operatorId,
                in.path("title").asString(null),
                null,
                "patrol.convert:" + inboxItemId,
                false));
        if (!"REJECTED".equals(r.status())) {
            inbox.reject(inboxItemId, RejectReason.OTHER, "converted to " + action, operatorId);
        }
        return r;
    }

    private void count(String rule, String outcome) {
        meters.counter("shop.agent.patrol", "rule", rule, "outcome", outcome).increment();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
    }
}
