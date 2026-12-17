package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteBrand;
import com.yuanyuan.notification.api.NotificationError;
import com.yuanyuan.notification.api.NotificationTemplateApi;
import com.yuanyuan.notification.domain.ConditionExpr;
import com.yuanyuan.notification.domain.TemplateRenderer;
import com.yuanyuan.notification.domain.TemplateVariables;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link NotificationTemplateApi} 实现（变更 iteration-5 #246–#248）。 */
@Service
class NotificationTemplateService implements NotificationTemplateApi {

    private static final String DRAFT = "DRAFT";
    private static final String ACTIVE = "ACTIVE";
    private static final String RETIRED = "RETIRED";
    private static final int BODY_MAX = 20_000;
    private static final int SUBJECT_MAX = 255;
    private static final Pattern CHANNEL_NAME = Pattern.compile("\"([A-Z]+)\"");
    private static final Pattern LOCALE = Pattern.compile("^[a-z]{2}-[A-Z]{2}$");
    /** 营销页脚的法定要素（CAN-SPAM：退订方式与实体地址），缺了发出去就违规。 */
    private static final Map<String, Set<String>> REQUIRED =
            Map.of(SendPolicy.FOOTER_TEMPLATE, Set.of("unsubscribeUrl", "companyName", "companyAddress"));

    /**
     * 不可停用、不可去掉已有渠道的映射（变更 iteration-5 #260）：FTC 邮购规则的延迟通知与自动取消（16 CFR 435）、产品召回（CPSC）、
     * 订单确认（收据）。代码评审维护：停用这些是合规事故，不是运营配置。
     */
    static final Set<String> REQUIRED_MAPPINGS = Set.of(
            "SHIPMENT_DELAYED",
            "SHIPMENT_DELAY_CONSENT_REQUIRED",
            "ORDER_AUTO_CANCELED",
            "PRODUCT_RECALL",
            "ORDER_CONFIRMED");

    private final NotificationTemplateMapper templates;
    private final EventTemplateMappingMapper mappings;
    private final Clock clock;

    NotificationTemplateService(
            NotificationTemplateMapper templates, EventTemplateMappingMapper mappings, Clock clock) {
        this.templates = templates;
        this.mappings = mappings;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<TemplateSummaryView> listTemplates() {
        Map<String, List<NotificationTemplateRow>> groups = new LinkedHashMap<>();
        for (NotificationTemplateRow r : templates.selectList(new QueryWrapper<NotificationTemplateRow>()
                .select(
                        "id",
                        "template_code",
                        "channel",
                        "locale",
                        "category",
                        "subject",
                        "version",
                        "status",
                        "updated_at")
                .orderByAsc("template_code", "channel", "locale")
                .orderByDesc("version"))) {
            groups.computeIfAbsent(r.templateCode + "|" + r.channel + "|" + r.locale, k -> new ArrayList<>())
                    .add(r);
        }
        List<TemplateSummaryView> out = new ArrayList<>();
        for (List<NotificationTemplateRow> rows : groups.values()) {
            NotificationTemplateRow head = rows.get(0);
            Optional<NotificationTemplateRow> active = firstOf(rows, ACTIVE);
            Optional<NotificationTemplateRow> draft = firstOf(rows, DRAFT);
            out.add(new TemplateSummaryView(
                    head.templateCode,
                    head.channel,
                    head.locale,
                    head.category,
                    active.map(r -> r.subject).orElse(head.subject),
                    active.map(r -> r.version).orElse(null),
                    draft.map(r -> r.version).orElse(null),
                    instant(rows.stream()
                            .map(r -> r.updatedAt)
                            .max(Comparator.naturalOrder())
                            .orElse(null))));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public TemplateDetailView getTemplate(TemplateKey key) {
        return detail(key, versions(key));
    }

    @Override
    @Transactional
    public TemplateDetailView saveDraft(SaveTemplateDraftCommand cmd) {
        List<NotificationTemplateRow> rows = versions(cmd.key());
        validate(cmd.key(), rows, cmd.subject(), cmd.body());
        LocalDateTime now = now();
        Optional<NotificationTemplateRow> draft = firstOf(rows, DRAFT);
        String subject = blankToNull(cmd.subject());
        if (draft.isPresent()) {
            NotificationTemplateRow d = draft.get();
            int n = templates.update(
                    null,
                    new UpdateWrapper<NotificationTemplateRow>()
                            .set("subject", subject)
                            .set("body", cmd.body())
                            .set("updated_by", cmd.operatorId())
                            .set("updated_at", now)
                            .eq("id", d.id)
                            .eq("status", DRAFT)
                            .eq("updated_at", utc(cmd.expectedDraftUpdatedAt())));
            if (n != 1) {
                throw new BizException(NotificationError.NOTIFY_TEMPLATE_CONFLICT);
            }
        } else {
            NotificationTemplateRow head = rows.get(0);
            NotificationTemplateRow row = new NotificationTemplateRow();
            row.templateCode = head.templateCode;
            row.channel = head.channel;
            row.locale = head.locale;
            row.category = head.category;
            row.subject = subject;
            row.body = cmd.body();
            row.version = rows.stream().mapToInt(r -> r.version).max().orElse(0) + 1;
            row.status = DRAFT;
            row.updatedBy = cmd.operatorId();
            row.createdAt = now;
            row.updatedAt = now;
            try {
                templates.insert(row);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw new BizException(NotificationError.NOTIFY_TEMPLATE_CONFLICT);
            }
        }
        return detail(cmd.key(), versions(cmd.key()));
    }

    @Override
    @Transactional
    public TemplateDetailView publish(PublishTemplateCommand cmd) {
        List<NotificationTemplateRow> rows = versions(cmd.key());
        NotificationTemplateRow draft = firstOf(rows, DRAFT)
                .filter(d -> d.version == cmd.draftVersion())
                .orElseThrow(() -> new BizException(NotificationError.NOTIFY_TEMPLATE_CONFLICT));
        // 发布时再校验一次：保存草稿之后 ACTIVE 可能已变（变量集合随之变化）
        validate(cmd.key(), rows, draft.subject, draft.body);
        LocalDateTime now = now();
        int n = templates.update(
                null,
                new UpdateWrapper<NotificationTemplateRow>()
                        .set("status", ACTIVE)
                        .set("updated_by", cmd.operatorId())
                        .set("updated_at", now)
                        .eq("id", draft.id)
                        .eq("status", DRAFT)
                        .eq("updated_at", utc(cmd.expectedDraftUpdatedAt())));
        if (n != 1) {
            throw new BizException(NotificationError.NOTIFY_TEMPLATE_CONFLICT);
        }
        templates.update(
                null,
                new UpdateWrapper<NotificationTemplateRow>()
                        .set("status", RETIRED)
                        .set("updated_at", now)
                        .eq("template_code", draft.templateCode)
                        .eq("channel", draft.channel)
                        .eq("locale", draft.locale)
                        .eq("status", ACTIVE)
                        .ne("id", draft.id));
        return detail(cmd.key(), versions(cmd.key()));
    }

    @Override
    @Transactional(readOnly = true)
    public TemplatePreviewView preview(TemplateKey key, String subject, String body, Map<String, String> variables) {
        List<NotificationTemplateRow> rows = versions(key);
        Map<String, String> values = new HashMap<>();
        allowedVariables(key, rows).forEach(v -> values.put(v, "[" + v + "]"));
        TemplateVariables.of(subject, body).forEach(v -> values.putIfAbsent(v, "[" + v + "]"));
        // 全局变量品牌名按本站实际值预览
        values.put(TemplateRenderer.BRAND, SiteBrand.name());
        if (variables != null) {
            values.putAll(variables);
        }
        return new TemplatePreviewView(TemplateRenderer.render(subject, values), TemplateRenderer.render(body, values));
    }

    @Override
    @Transactional(readOnly = true)
    public List<EventMappingView> listMappings() {
        return mappings.listAll().stream()
                .map(NotificationTemplateService::view)
                .toList();
    }

    @Override
    @Transactional
    public EventMappingView updateMapping(UpdateEventMappingCommand cmd) {
        EventTemplateMappingMapper.MappingRow row = mappings.find(cmd.id());
        if (row == null) {
            throw new BizException(NotificationError.NOTIFY_MAPPING_NOT_FOUND);
        }
        List<String> channels = cmd.channels() == null ? List.of() : new ArrayList<>(new TreeSet<>(cmd.channels()));
        if (channels.isEmpty()) {
            throw invalid("channels");
        }
        for (String channel : channels) {
            Long active = templates.selectCount(new QueryWrapper<NotificationTemplateRow>()
                    .eq("template_code", row.templateCode)
                    .eq("channel", channel)
                    .eq("status", ACTIVE));
            if (active == null || active == 0) {
                throw new BizException(
                        NotificationError.NOTIFY_TEMPLATE_INVALID,
                        MessageText.variant(NotificationError.NOTIFY_TEMPLATE_INVALID, "channelNoTemplate", channel));
            }
        }
        if (REQUIRED_MAPPINGS.contains(row.templateCode)
                && (!cmd.enabled() || !channels.containsAll(view(row).channels()))) {
            throw new BizException(
                    NotificationError.NOTIFY_TEMPLATE_INVALID,
                    MessageText.variant(
                            NotificationError.NOTIFY_TEMPLATE_INVALID, "requiredMapping", row.templateCode));
        }
        String condition = validatedCondition(row, cmd.filterExpr());
        String json = "[\"" + String.join("\",\"", channels) + "\"]";
        if (mappings.updateIfVersion(cmd.id(), cmd.enabled(), json, cmd.expectedVersion(), cmd.operatorId(), now())
                != 1) {
            throw new BizException(NotificationError.NOTIFY_TEMPLATE_CONFLICT);
        }
        if (!condition.equals(row.filterExpr == null ? "" : row.filterExpr)) {
            mappings.updateCondition(cmd.id(), condition);
        }
        return view(mappings.find(cmd.id()));
    }

    private void validate(TemplateKey key, List<NotificationTemplateRow> rows, String subject, String body) {
        if (body == null || body.isBlank() || body.length() > BODY_MAX) {
            throw invalid("body");
        }
        if (subject != null && subject.length() > SUBJECT_MAX) {
            throw invalid("subject");
        }
        boolean activeHasSubject = firstOf(rows, ACTIVE)
                .map(r -> r.subject != null && !r.subject.isBlank())
                .orElse(false);
        if (activeHasSubject && (subject == null || subject.isBlank())) {
            throw invalid("subject");
        }
        Set<String> used = TemplateVariables.of(subject, body);
        Set<String> allowed = allowedVariables(key, rows);
        for (String v : used) {
            if (!allowed.contains(v) && !TemplateRenderer.BRAND.equals(v)) {
                throw new BizException(
                        NotificationError.NOTIFY_TEMPLATE_INVALID,
                        MessageText.variant(NotificationError.NOTIFY_TEMPLATE_INVALID, "unknownVariable", v));
            }
        }
        for (String v : REQUIRED.getOrDefault(key.templateCode(), Set.of())) {
            if (!used.contains(v)) {
                throw new BizException(
                        NotificationError.NOTIFY_TEMPLATE_INVALID,
                        MessageText.variant(NotificationError.NOTIFY_TEMPLATE_INVALID, "missingVariable", v));
            }
        }
    }

    /** 当前语言的 ACTIVE；新语言还没发布过时以默认语言为准（事件负载是同一份）。 */
    private Set<String> allowedVariables(TemplateKey key, List<NotificationTemplateRow> rows) {
        Optional<NotificationTemplateRow> active = firstOf(rows, ACTIVE);
        if (active.isEmpty() && !NotificationSendService.DEFAULT_LOCALE.equals(key.locale())) {
            active = templates
                    .selectList(new QueryWrapper<NotificationTemplateRow>()
                            .eq("template_code", key.templateCode())
                            .eq("channel", key.channel())
                            .eq("locale", NotificationSendService.DEFAULT_LOCALE)
                            .eq("status", ACTIVE))
                    .stream()
                    .findFirst();
        }
        return active.map(r -> TemplateVariables.of(r.subject, r.body)).orElseGet(TreeSet::new);
    }

    @Override
    @Transactional
    public TemplateDetailView createLocale(TemplateKey source, String locale, long operatorId) {
        if (locale == null || !LOCALE.matcher(locale).matches()) {
            throw invalid("locale");
        }
        NotificationTemplateRow from = firstOf(versions(source), ACTIVE)
                .orElseThrow(() -> new BizException(NotificationError.NOTIFY_TEMPLATE_UNKNOWN));
        TemplateKey target = new TemplateKey(source.templateCode(), source.channel(), locale);
        Long existing = templates.selectCount(new QueryWrapper<NotificationTemplateRow>()
                .eq("template_code", target.templateCode())
                .eq("channel", target.channel())
                .eq("locale", locale));
        if (existing != null && existing > 0) {
            throw new BizException(NotificationError.NOTIFY_TEMPLATE_CONFLICT);
        }
        LocalDateTime now = now();
        NotificationTemplateRow row = new NotificationTemplateRow();
        row.templateCode = from.templateCode;
        row.channel = from.channel;
        row.locale = locale;
        row.category = from.category;
        row.subject = from.subject;
        row.body = from.body;
        row.version = 1;
        row.status = DRAFT;
        row.updatedBy = operatorId;
        row.createdAt = now;
        row.updatedAt = now;
        try {
            templates.insert(row);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BizException(NotificationError.NOTIFY_TEMPLATE_CONFLICT);
        }
        return detail(target, versions(target));
    }

    /** 条件校验：语法、合规必发不能带条件、变量必须是模板已有的（写错名字会让条件永远不成立）。 */
    private String validatedCondition(EventTemplateMappingMapper.MappingRow row, String expr) {
        if (expr == null) {
            return row.filterExpr == null ? "" : row.filterExpr;
        }
        String e = expr.strip();
        if (e.isEmpty()) {
            return "";
        }
        if (REQUIRED_MAPPINGS.contains(row.templateCode)) {
            throw new BizException(
                    NotificationError.NOTIFY_TEMPLATE_INVALID,
                    MessageText.variant(
                            NotificationError.NOTIFY_TEMPLATE_INVALID, "requiredMappingCondition", row.templateCode));
        }
        ConditionExpr parsed;
        try {
            parsed = ConditionExpr.parse(e);
        } catch (ConditionExpr.InvalidConditionException ex) {
            throw invalid("condition");
        }
        Set<String> known = new TreeSet<>();
        for (String channel : view(row).channels()) {
            TemplateKey key = new TemplateKey(row.templateCode, channel, NotificationSendService.DEFAULT_LOCALE);
            known.addAll(allowedVariables(key, versions(key)));
        }
        known.add(ConditionExpr.TAGS_VARIABLE);
        for (String field : parsed.fields()) {
            if (!known.contains(field)) {
                throw new BizException(
                        NotificationError.NOTIFY_TEMPLATE_INVALID,
                        MessageText.variant(NotificationError.NOTIFY_TEMPLATE_INVALID, "conditionField", field));
            }
        }
        return e;
    }

    private List<NotificationTemplateRow> versions(TemplateKey key) {
        List<NotificationTemplateRow> rows = templates.selectList(new QueryWrapper<NotificationTemplateRow>()
                .eq("template_code", key.templateCode())
                .eq("channel", key.channel())
                .eq("locale", key.locale())
                .orderByDesc("version"));
        if (rows.isEmpty()) {
            throw new BizException(NotificationError.NOTIFY_TEMPLATE_UNKNOWN);
        }
        return rows;
    }

    private TemplateDetailView detail(TemplateKey key, List<NotificationTemplateRow> rows) {
        return new TemplateDetailView(
                key.templateCode(),
                key.channel(),
                key.locale(),
                rows.get(0).category,
                List.copyOf(allowedVariables(key, rows)),
                REQUIRED.getOrDefault(key.templateCode(), Set.of()).stream()
                        .sorted()
                        .toList(),
                rows.stream()
                        .map(r -> new TemplateVersionView(
                                r.version, r.status, r.subject, r.body, r.updatedBy, instant(r.updatedAt)))
                        .toList());
    }

    private static Optional<NotificationTemplateRow> firstOf(List<NotificationTemplateRow> rows, String status) {
        return rows.stream().filter(r -> status.equals(r.status)).findFirst();
    }

    private static EventMappingView view(EventTemplateMappingMapper.MappingRow r) {
        List<String> channels = new ArrayList<>();
        Matcher m = CHANNEL_NAME.matcher(r.channels == null ? "" : r.channels);
        while (m.find()) {
            channels.add(m.group(1));
        }
        return new EventMappingView(
                r.id,
                r.eventType,
                r.recipientRole,
                r.templateCode,
                channels,
                r.conditionExpr,
                r.filterExpr == null ? "" : r.filterExpr,
                Boolean.TRUE.equals(r.enabled),
                r.version,
                instant(r.updatedAt),
                REQUIRED_MAPPINGS.contains(r.templateCode));
    }

    private static BizException invalid(String variant) {
        return new BizException(
                NotificationError.NOTIFY_TEMPLATE_INVALID,
                MessageText.variant(NotificationError.NOTIFY_TEMPLATE_INVALID, variant));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private LocalDateTime now() {
        return utc(clock.instant());
    }

    private static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
