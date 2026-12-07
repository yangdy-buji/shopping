package com.yuanyuan.cs.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CsSettingsApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.cs.domain.SlaRules;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.QueueMapper;
import com.yuanyuan.cs.infrastructure.QueueMemberMapper;
import com.yuanyuan.cs.infrastructure.QueueRow;
import com.yuanyuan.cs.infrastructure.SlaPolicyMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyRow;
import com.yuanyuan.events.cs.CaseSlaEscalated;
import com.yuanyuan.user.api.AdminAccountApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 超时升级与自动分派（客服 §6，变更 iteration-5 #362–#365）。升级不动工单 version（与坐席操作互不冲突），靠 escalation_level 条件更新防重复；
 * 自动分派走 {@link CaseService#assign}（version 冲突说明有人抢先，跳过），任务兜底建单时没有成员的工单。
 */
@Service
class CaseSlaService implements CsSettingsApi {

    static final String RE_ESCALATE = "cs.sla.re-escalate-minutes";
    static final int DEFAULT_RE_ESCALATE = 240;
    private static final int MAX_LEVEL = 2;
    private static final Logger log = LoggerFactory.getLogger(CaseSlaService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static final String REQUIRE_ONLINE = "cs.assign.require-online";
    static final String ONLINE_WINDOW = "cs.assign.online-window-minutes";
    private static final int DEFAULT_ONLINE_WINDOW = 5;
    private static final Set<String> PRESENCE = Set.of("ONLINE", "AWAY", "OFFLINE");
    private static final tools.jackson.core.type.TypeReference<List<String>> SKILLS =
            new tools.jackson.core.type.TypeReference<>() {};

    private final CaseMapper cases;
    private final CaseService service;
    private final CaseSla sla;
    private final SlaPolicyMapper policies;
    private final QueueMapper queues;
    private final QueueMemberMapper members;
    private final com.yuanyuan.cs.infrastructure.AgentPresenceMapper presence;
    private final AdminAccountApi accounts;
    private final SysConfig config;
    private final ApplicationEventPublisher publisher;
    private final TransactionTemplate tx;
    private final Clock clock;

    CaseSlaService(
            CaseMapper cases,
            CaseService service,
            CaseSla sla,
            SlaPolicyMapper policies,
            QueueMapper queues,
            QueueMemberMapper members,
            com.yuanyuan.cs.infrastructure.AgentPresenceMapper presence,
            AdminAccountApi accounts,
            SysConfig config,
            ApplicationEventPublisher publisher,
            PlatformTransactionManager txm,
            Clock clock) {
        this.cases = cases;
        this.service = service;
        this.sla = sla;
        this.policies = policies;
        this.queues = queues;
        this.members = members;
        this.presence = presence;
        this.accounts = accounts;
        this.config = config;
        this.publisher = publisher;
        this.tx = new TransactionTemplate(txm);
        this.clock = clock;
    }

    /** 扫一批到期工单并升级，返回本批处理的工单数（调用方按批继续）。 */
    int sweep(int batch) {
        Instant now = clock.instant();
        Duration gap = Duration.ofMinutes(config.getInt(RE_ESCALATE, DEFAULT_RE_ESCALATE));
        LocalDateTime before = CsSupport.ldt(now.minus(gap));
        List<CaseRow> due = cases.slaDue(CsSupport.ldt(now), before, MAX_LEVEL, batch);
        int n = 0;
        for (CaseRow r : due) {
            // 逐条隔离（变更 iteration-5 #828）：一张工单升级失败不中断同批后面的，下一轮再试
            try {
                Boolean did = tx.execute(st -> escalate(r, now));
                n += Boolean.TRUE.equals(did) ? 1 : 0;
            } catch (RuntimeException e) {
                log.error(
                        "cs sla escalation failed: case={} cause={}",
                        r.caseNo,
                        e.getClass().getSimpleName());
            }
        }
        return n;
    }

    private boolean escalate(CaseRow r, Instant now) {
        Optional<String> breach = SlaRules.breach(
                CsSupport.instant(r.slaFirstResponseAt),
                CsSupport.instant(r.slaResolveAt),
                CsSupport.instant(r.slaPausedAt),
                now);
        if (breach.isEmpty()) {
            return false;
        }
        int level = r.escalationLevel == null ? 0 : r.escalationLevel;
        int next = level + 1;
        SlaPolicyRow policy = sla.policy(r.queueCode, r.priority, r.channel);
        Optional<SlaRules.Step> step = SlaRules.stepFor(next, sla.steps(policy));
        LocalDateTime at = CsSupport.ldt(now);
        if (step.isEmpty()) {
            // 策略没有下一级：只记时间，这一轮间隔内不再扫到
            cases.deferEscalation(r.caseNo, level, at);
            return false;
        }
        if (cases.escalate(r.caseNo, level, next, at) == 0) {
            return false;
        }
        service.timeline(
                r.caseNo,
                null,
                "SLA_BREACHED",
                r.status,
                r.status,
                "SYSTEM",
                0L,
                breach.get() + " level=" + next + " notify=" + step.get().notifyRole(),
                null,
                CaseVisibility.INTERNAL,
                now);
        publisher.publishEvent(new CaseSlaEscalated(
                DomainEvent.newEventId(),
                r.caseNo,
                now,
                r.caseNo,
                next,
                step.get().notifyRole(),
                breach.get(),
                r.queueCode,
                r.priority,
                r.bizCode));
        return true;
    }

    /** 分派一张工单：队列非 MANUAL、有可用成员时。返回是否分派成功。 */
    boolean autoAssign(String caseNo) {
        CaseRow r = cases.findByNo(caseNo);
        if (r == null || r.assigneeId != null || !CaseStatus.NEW.name().equals(r.status)) {
            return false;
        }
        String mode = queues.assignMode(r.queueCode);
        Set<Long> online = onlineStaff();
        List<SlaRules.Agent> agents = new ArrayList<>();
        for (QueueMemberMapper.MemberRow m : members.list(r.queueCode)) {
            if (usable(m.staffId)) {
                agents.add(new SlaRules.Agent(
                        new SlaRules.Candidate(
                                m.staffId, CsSupport.instant(m.lastAssignedAt), m.openCases == null ? 0 : m.openCases),
                        online.contains(m.staffId),
                        Set.copyOf(skills(m.skills))));
            }
        }
        Optional<Long> picked =
                SlaRules.pick(mode, SlaRules.eligible(agents, r.type, config.getBoolean(REQUIRE_ONLINE, true)));
        if (picked.isEmpty()) {
            return false;
        }
        try {
            tx.executeWithoutResult(st -> {
                service.assign(caseNo, picked.get(), 0L);
                members.touch(r.queueCode, picked.get(), CsSupport.ldt(clock.instant()));
            });
            return true;
        } catch (BizException e) {
            log.info(
                    "auto assign skipped for case {}: {}", caseNo, e.errorCode().code());
            return false;
        }
    }

    private Set<Long> onlineStaff() {
        int window = config.getInt(ONLINE_WINDOW, DEFAULT_ONLINE_WINDOW);
        return Set.copyOf(presence.onlineSince(CsSupport.ldt(clock.instant().minus(Duration.ofMinutes(window)))));
    }

    private static List<String> skills(String json) {
        return json == null || json.isBlank() ? List.of() : JSON.readValue(json, SKILLS);
    }

    /** 任务兜底：非 MANUAL 队列里还没人的 NEW 工单（包括之前没人在线留下的）。 */
    int assignPending(int batch) {
        int n = 0;
        for (String no : cases.unassignedInAutoQueues(batch)) {
            n += autoAssign(no) ? 1 : 0;
        }
        return n;
    }

    private boolean usable(long staffId) {
        try {
            return "ACTIVE".equals(accounts.getAccount(staffId).status());
        } catch (BizException e) {
            return false;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<QueueView> listQueues() {
        return queues.list().stream().map(CaseSlaService::queueView).toList();
    }

    private static QueueView queueView(QueueRow q) {
        return new QueueView(
                q.queueCode,
                q.name,
                q.caseTypes == null ? List.of() : JSON.readValue(q.caseTypes, new TypeReference<List<String>>() {}),
                q.assignMode,
                q.businessHours == null
                        ? Map.of()
                        : JSON.readValue(q.businessHours, new TypeReference<Map<String, Object>>() {}),
                "ACTIVE".equals(q.status));
    }

    @Override
    @Transactional(readOnly = true)
    public List<SlaPolicyView> listSlaPolicies() {
        return policies.listActive().stream()
                .map(p -> new SlaPolicyView(
                        p.queueCode,
                        Priority.valueOf(p.priority),
                        p.channel,
                        p.firstResponseMinutes,
                        p.resolveMinutes,
                        Integer.valueOf(1).equals(p.businessHoursOnly),
                        p.escalation == null
                                ? List.of()
                                : JSON.readValue(p.escalation, new TypeReference<List<Map<String, Object>>>() {})))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<QueueMemberView> listMembers(String queueCode) {
        Set<Long> online = onlineStaff();
        return members.list(queueCode).stream()
                .map(m -> new QueueMemberView(
                        m.queueCode,
                        m.staffId,
                        CsSupport.instant(m.lastAssignedAt),
                        m.openCases == null ? 0 : m.openCases,
                        skills(m.skills),
                        online.contains(m.staffId)))
                .toList();
    }

    @Override
    @Transactional
    public void saveMemberSkills(String queueCode, long staffId, List<String> skills) {
        List<String> clean =
                skills == null ? List.of() : skills.stream().distinct().sorted().toList();
        for (String s : clean) {
            if (java.util.Arrays.stream(com.yuanyuan.cs.api.CaseType.values())
                    .noneMatch(t -> t.name().equals(s))) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.skillInvalid"));
            }
        }
        members.setSkills(queueCode, staffId, clean.isEmpty() ? null : JSON.writeValueAsString(clean));
    }

    @Override
    @Transactional
    public String heartbeat(long staffId) {
        presence.heartbeat(staffId, CsSupport.ldt(clock.instant()));
        return presence.status(staffId);
    }

    @Override
    @Transactional
    public void setPresence(long staffId, String status) {
        if (!PRESENCE.contains(status)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.presenceInvalid"));
        }
        presence.setStatus(staffId, status, CsSupport.ldt(clock.instant()));
    }

    @Override
    @Transactional
    public void saveMembers(String queueCode, List<Long> staffIds, long operatorId) {
        Map<Long, QueueMemberMapper.MemberRow> previous = new java.util.HashMap<>();
        members.list(queueCode).forEach(m -> previous.put(m.staffId, m));
        members.clear(queueCode);
        LocalDateTime now = CsSupport.ldt(clock.instant());
        for (Long id : new java.util.LinkedHashSet<>(staffIds == null ? List.<Long>of() : staffIds)) {
            QueueMemberMapper.MemberRow was = previous.get(id);
            members.add(
                    queueCode,
                    id,
                    was == null ? null : was.lastAssignedAt,
                    was == null ? null : was.skills,
                    operatorId,
                    now);
        }
    }
}
