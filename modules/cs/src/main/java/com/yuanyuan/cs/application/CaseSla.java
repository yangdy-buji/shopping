package com.yuanyuan.cs.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.domain.BusinessCalendar;
import com.yuanyuan.cs.domain.SlaRules;
import com.yuanyuan.cs.infrastructure.QueueMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyRow;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 处理时限计算（客服 §6）：business_hours_only 的策略，首次响应按队列该渠道的服务时间 + 节假日表计时；否则、没配服务时间时、以及解决时限都按自然时间。
 * 节假日表在 sys_config cs.sla.holidays（JSON 数组，yyyy-MM-dd，后台“参数”可改），写错时当作没有节假日并记日志，不影响建单。
 */
@Component
class CaseSla {

    static final String HOLIDAYS = "cs.sla.holidays";
    static final String PEAK = "cs.sla.peak";
    private static final Logger log = LoggerFactory.getLogger(CaseSla.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Map<String, String>>> HOURS = new TypeReference<>() {};
    private static final TypeReference<List<Map<String, Object>>> STEPS = new TypeReference<>() {};
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    private final SlaPolicyMapper slas;
    private final QueueMapper queues;
    private final SysConfig config;

    CaseSla(SlaPolicyMapper slas, QueueMapper queues, SysConfig config) {
        this.slas = slas;
        this.queues = queues;
        this.config = config;
    }

    /** 渠道精确匹配优先于 *；没有该优先级的策略时取 P3。 */
    SlaPolicyRow policy(String queue, String priority, String channel) {
        List<SlaPolicyRow> m = slas.match(queue, priority, channel);
        if (m.isEmpty() && !"P3".equals(priority)) {
            m = slas.match(queue, "P3", channel);
        }
        return m.isEmpty() ? null : m.getFirst();
    }

    Instant deadline(SlaPolicyRow policy, String queue, String channel, Instant start, int minutes) {
        return calendar(policy, queue, channel)
                .map(c -> c.add(start, minutes))
                .orElseGet(() -> start.plus(Duration.ofMinutes(minutes)));
    }

    /** 高峰档（客服 §6，变更 iteration-5 #493）：建单日（站点业务日时区）落在 cs.sla.peak 的窗口内时放宽时限；写错时不放宽并记日志，不影响建单。 */
    int peakAdjusted(int minutes, Instant at) {
        Optional<String> raw = config.get(PEAK);
        if (raw.isEmpty() || raw.get().isBlank()) {
            return minutes;
        }
        try {
            tools.jackson.databind.JsonNode peak = JSON.readTree(raw.get());
            LocalDate day = at.atZone(SiteContext.businessZone()).toLocalDate();
            for (tools.jackson.databind.JsonNode w : peak.path("windows")) {
                if (!day.isBefore(LocalDate.parse(w.path("from").asString()))
                        && !day.isAfter(LocalDate.parse(w.path("to").asString()))) {
                    return SlaRules.peakMinutes(
                            minutes,
                            new java.math.BigDecimal(peak.path("multiplier").asString("1")));
                }
            }
        } catch (RuntimeException e) {
            log.warn(
                    "cs.sla.peak is invalid, ignoring peak windows: {}",
                    e.getClass().getSimpleName());
        }
        return minutes;
    }

    List<SlaRules.Step> steps(SlaPolicyRow policy) {
        if (policy == null || policy.escalation == null || policy.escalation.isBlank()) {
            return List.of();
        }
        return JSON.readValue(policy.escalation, STEPS).stream()
                .filter(m -> m.get("level") instanceof Number && m.get("notifyRole") != null)
                .map(m -> new SlaRules.Step(((Number) m.get("level")).intValue(), String.valueOf(m.get("notifyRole"))))
                .toList();
    }

    private Optional<BusinessCalendar> calendar(SlaPolicyRow policy, String queue, String channel) {
        if (policy == null || !Integer.valueOf(1).equals(policy.businessHoursOnly)) {
            return Optional.empty();
        }
        try {
            String json = queues.businessHours(queue);
            Map<String, Map<String, String>> hours = json == null ? Map.of() : JSON.readValue(json, HOURS);
            Map<String, String> h = hours.get(channel);
            if (h == null) {
                return Optional.empty();
            }
            return Optional.of(new BusinessCalendar(
                    ZoneId.of(h.get("zone")),
                    LocalTime.parse(h.get("open")),
                    LocalTime.parse(h.get("close")),
                    holidays()));
        } catch (RuntimeException e) {
            log.warn("business hours of queue {} are invalid, falling back to natural time", queue, e);
            return Optional.empty();
        }
    }

    private Set<LocalDate> holidays() {
        Optional<String> raw = config.get(HOLIDAYS);
        if (raw.isEmpty() || raw.get().isBlank()) {
            return Set.of();
        }
        try {
            Set<LocalDate> out = new HashSet<>();
            JSON.readValue(raw.get(), STRINGS).forEach(d -> out.add(LocalDate.parse(d)));
            return out;
        } catch (RuntimeException e) {
            log.warn("sys_config {} is invalid, ignoring holidays", HOLIDAYS, e);
            return Set.of();
        }
    }
}
