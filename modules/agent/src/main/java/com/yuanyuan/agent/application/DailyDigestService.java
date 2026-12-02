package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.domain.DigestNumbers;
import com.yuanyuan.agent.infrastructure.DigestRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.report.api.OpsDashboardApi;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.Permissions;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 每日经营摘要邮件（平台 SPI 计划 N3 步骤 4；AI 自动化页「财务与运维 → 经营日报」L2：数字来自报表接口，AI 只写解读；「组成 → 收件箱：每天一封摘要邮件」）。
 *
 * <ol>
 *   <li>开关 {@code agent.daily-digest}（默认关）关闭时什么都不做。
 *   <li>数字（前一洛杉矶业务日）：report {@link OpsDashboardApi#metrics}（GMV、实付、支付单数、买家数、退款、支付成功率、退款率，近 7 日合计）、
 *       inventory {@link StockManageApi#listStock}（低于预警阈值的库存行，当前快照）、supply {@link SupplyExceptionApi#list}（未结的供应链异常工单，
 *       当前快照）、本模块收件箱与动作记录（待我处理、当天新进、自动执行、批准后执行、驳回、撤销）。数字由 {@link DigestNumbers} 格式化，不经 AI。
 *   <li>解读：开关 {@code agent.daily-digest.ai} 打开时把上述数字（不含任何个人信息、不含编号）交给 {@link AiCompletionApi}（角色 finance、技能
 *       daily-digest、提示词 {@code daily-digest} v1、结构化输出 {highlights, risks}）；解读里出现输入中没有的数字即整段作废（双重校验）。
 *       AI 关闭、超预算、不可用、输出不合法或校验不过时，邮件只含数字并注明未生成解读（资源 key {@code AGT_DIGEST.NO_INTERPRETATION}）。
 *   <li>发送：notification {@link NotificationSendApi#sendNow}，模板 {@code AGENT_DAILY_DIGEST}、收件人类型 ADMIN、
 *       {@code requestId = digest:<业务日>:<员工 id>}（同一天重跑不重复发信）。收件人见 {@link #recipients()}；地址只用于本次发送、不写日志。
 * </ol>
 * 不加事务：AI 调用在事务外，发送各自幂等。
 */
@Service
public class DailyDigestService {

    private static final Logger log = LoggerFactory.getLogger(DailyDigestService.class);

    static final String FLAG = "agent.daily-digest";
    static final String AI_FLAG = "agent.daily-digest.ai";
    static final String RECIPIENTS_KEY = "agent.daily-digest.recipients";
    static final String TEMPLATE = "AGENT_DAILY_DIGEST";
    static final String PROMPT = "daily-digest";
    static final int PROMPT_VERSION = 1;
    static final String NO_INTERPRETATION_KEY = "AGT_DIGEST.NO_INTERPRETATION";
    static final long SELLER_ID = 1L;
    /** 本站点的自营身份（站点身份见 {@link SiteIdentity}，变更 cn-#3）。 */
    static BizContext biz() {
        return BizContext.of(SiteIdentity.self());
    }

    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    static final int SUPPLY_LIST_CAP = 200;
    static final int LOW_STOCK_SAMPLE = 5;
    static final int MAX_POINTS = 3;
    static final String SCHEMA = "{\"type\":\"object\",\"properties\":{"
            + "\"highlights\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},"
            + "\"risks\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},"
            + "\"required\":[\"highlights\",\"risks\"],\"additionalProperties\":false}";

    /** 交给 AI 的变量（只有格式化后的数字与业务日）；邮件另加样例 offer、链接与解读。 */
    static final List<String> AI_VARIABLES = List.of(
            "businessDay",
            "gmv",
            "paidAmount",
            "paidOrders",
            "buyers",
            "last7Gmv",
            "last7PaidOrders",
            "refundAmount",
            "refundRate",
            "paySuccessRate",
            "lowStockCount",
            "supplyExceptionsOpen",
            "inboxPending",
            "inboxCreated",
            "actionsAutoExecuted",
            "actionsApproved",
            "actionsRejected",
            "actionsRolledBack");

    private final FeatureFlags flags;
    private final SysConfig config;
    private final OpsDashboardApi dashboard;
    private final StockManageApi stock;
    private final SupplyExceptionApi supply;
    private final DigestRepository digest;
    private final AiCompletionApi ai;
    private final NotificationSendApi sender;
    private final AdminAccountApi accounts;
    private final Clock clock;
    private final String adminBaseUrl;
    private final JsonMapper json = JsonMapper.builder().build();

    DailyDigestService(
            FeatureFlags flags,
            SysConfig config,
            OpsDashboardApi dashboard,
            StockManageApi stock,
            SupplyExceptionApi supply,
            DigestRepository digest,
            AiCompletionApi ai,
            NotificationSendApi sender,
            AdminAccountApi accounts,
            Clock clock,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl) {
        this.flags = flags;
        this.config = config;
        this.dashboard = dashboard;
        this.stock = stock;
        this.supply = supply;
        this.digest = digest;
        this.ai = ai;
        this.sender = sender;
        this.accounts = accounts;
        this.clock = clock;
        this.adminBaseUrl = adminBaseUrl;
    }

    /**
     * 一次运行的结果。
     *
     * @param sent 本次投递的收件人数（重跑时同一 requestId 返回首次结果，也计入）
     * @param interpretation 是否带了 AI 解读
     * @param aiOutcome AI 的结果（OK / 错误码 / DISABLED / UNGROUNDED / INVALID），供日志与测试
     */
    public record Run(
            LocalDate businessDay,
            boolean enabled,
            Map<String, String> variables,
            int sent,
            boolean interpretation,
            String aiOutcome) {}

    /** 前一洛杉矶业务日。 */
    public LocalDate previousBusinessDay() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE)).minusDays(1);
    }

    public Run runForPreviousDay() {
        return run(previousBusinessDay());
    }

    public Run run(LocalDate businessDay) {
        if (!flags.isOn(FLAG)) {
            log.info("daily digest skipped: flag {} is off", FLAG);
            return new Run(businessDay, false, Map.of(), 0, false, "DISABLED");
        }
        Map<String, String> vars = numbers(businessDay);
        String aiOutcome;
        String interpretation = null;
        if (!flags.isOn(AI_FLAG)) {
            aiOutcome = "DISABLED";
        } else {
            Interpretation i = interpret(vars, businessDay);
            aiOutcome = i.outcome();
            interpretation = i.text();
        }
        boolean withAi = interpretation != null;
        vars.put(
                "interpretation",
                withAi
                        ? interpretation
                        : DefaultMessages.find(NO_INTERPRETATION_KEY, List.of()).orElse(""));
        vars.put("adminUrl", adminBaseUrl + "/agent/inbox");
        int sent = 0;
        for (Recipient r : recipients()) {
            try {
                NotificationSendApi.SendResult res = sender.sendNow(new NotificationSendApi.SendNowCommand(
                        "digest:" + businessDay + ":" + r.staffId(),
                        TEMPLATE,
                        "EMAIL",
                        "ADMIN",
                        r.staffId(),
                        r.email(),
                        vars));
                sent++;
                log.info("daily digest sent: day={}, staff={}, status={}", businessDay, r.staffId(), res.status());
            } catch (RuntimeException e) {
                log.warn(
                        "daily digest send failed: day={}, staff={}, cause={}",
                        businessDay,
                        r.staffId(),
                        e instanceof BizException b ? b.code() : e.getClass().getSimpleName());
            }
        }
        if (sent == 0) {
            log.warn("daily digest has no recipients: grant agent:inbox-all or set sys_config {}", RECIPIENTS_KEY);
        }
        return new Run(businessDay, true, Map.copyOf(vars), sent, withAi, aiOutcome);
    }

    /** 数字表（与交给 AI 的变量同一组字符串）。 */
    Map<String, String> numbers(LocalDate day) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("businessDay", day.toString());
        OpsDashboardApi.DashboardMetrics m = dashboard.metrics(day, SELLER_ID);
        OpsDashboardApi.Period d = m.today();
        OpsDashboardApi.Period w = m.last7Days();
        v.put("gmv", DigestNumbers.money(d == null ? null : d.gmv()));
        v.put("paidAmount", DigestNumbers.money(d == null ? null : d.paidAmount()));
        v.put("paidOrders", DigestNumbers.count(d == null ? 0 : d.paidOrders()));
        v.put("buyers", DigestNumbers.count(d == null ? 0 : d.buyers()));
        v.put("last7Gmv", DigestNumbers.money(w == null ? null : w.gmv()));
        v.put("last7PaidOrders", DigestNumbers.count(w == null ? 0 : w.paidOrders()));
        v.put("refundAmount", DigestNumbers.money(d == null ? null : d.refundAmount()));
        v.put("refundRate", DigestNumbers.percent(d == null ? null : d.refundRate()));
        v.put("paySuccessRate", DigestNumbers.percent(d == null ? null : d.paySuccessRate()));

        PageResult<StockManageApi.StockRowView> low = stock.listStock(new StockManageApi.StockListQuery(
                SELLER_ID, null, null, Boolean.TRUE, null, new PageQuery(1, LOW_STOCK_SAMPLE)));
        v.put("lowStockCount", DigestNumbers.count(low.total()));
        v.put(
                "lowStockOffers",
                low.items().isEmpty()
                        ? "-"
                        : String.join(
                                ", ",
                                low.items().stream()
                                        .map(s -> s.offerId() + " (" + DigestNumbers.decimal(s.available()) + ")")
                                        .toList()));

        v.put("supplyExceptionsOpen", supplyOpen());

        LocalDateTime from = day.atStartOfDay(BUSINESS_ZONE)
                .withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
        LocalDateTime to = day.plusDays(1)
                .atStartOfDay(BUSINESS_ZONE)
                .withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
        DigestRepository.ActionStats a = digest.stats(from, to);
        v.put("inboxPending", DigestNumbers.count(a.inboxPending()));
        v.put("inboxCreated", DigestNumbers.count(a.inboxCreated()));
        v.put("actionsAutoExecuted", DigestNumbers.count(a.autoExecuted()));
        v.put("actionsApproved", DigestNumbers.count(a.approvedExecuted()));
        v.put("actionsRejected", DigestNumbers.count(a.rejected()));
        v.put("actionsRolledBack", DigestNumbers.count(a.rolledBack()));
        return v;
    }

    private String supplyOpen() {
        try {
            int open =
                    supply.list(SupplyExceptionApi.OPEN, null, SUPPLY_LIST_CAP).size();
            int claimed = supply.list(SupplyExceptionApi.CLAIMED, null, SUPPLY_LIST_CAP)
                    .size();
            int total = open + claimed;
            return total >= SUPPLY_LIST_CAP ? DigestNumbers.count(SUPPLY_LIST_CAP) + "+" : DigestNumbers.count(total);
        } catch (RuntimeException e) {
            log.warn(
                    "daily digest: supply exceptions unavailable, cause={}",
                    e.getClass().getSimpleName());
            return DigestNumbers.NOT_AVAILABLE;
        }
    }

    record Interpretation(String text, String outcome) {}

    Interpretation interpret(Map<String, String> vars, LocalDate day) {
        Map<String, String> input = new LinkedHashMap<>();
        AI_VARIABLES.forEach(k -> input.put(k, vars.get(k)));
        AiCallResult r;
        try {
            r = ai.complete(new AiCallCommand(
                    biz(), "finance", PROMPT, PROMPT, PROMPT_VERSION, input, Optional.of(SCHEMA), "STANDARD"));
        } catch (BizException e) {
            log.info("daily digest without AI commentary: {}", e.code());
            return new Interpretation(null, e.code());
        } catch (RuntimeException e) {
            log.warn(
                    "daily digest without AI commentary: cause={}", e.getClass().getSimpleName());
            return new Interpretation(null, "FAILED");
        }
        if (!r.ok()) {
            log.info("daily digest without AI commentary: outcome={}, call={}", r.outcome(), r.callId());
            return new Interpretation(null, r.outcome().name());
        }
        List<String> highlights;
        List<String> risks;
        try {
            JsonNode root = json.readTree(r.text());
            highlights = strings(root.get("highlights"));
            risks = strings(root.get("risks"));
        } catch (RuntimeException e) {
            log.warn("daily digest AI output unreadable: call={}", r.callId());
            return new Interpretation(null, "INVALID");
        }
        List<String> all = new ArrayList<>(highlights);
        all.addAll(risks);
        Set<String> alsoAllowed = new HashSet<>(List.of(
                "7",
                String.valueOf(day.getYear()),
                String.valueOf(day.getMonthValue()),
                String.valueOf(day.getDayOfMonth())));
        if (!DigestNumbers.grounded(all, input.values(), alsoAllowed)) {
            log.warn("daily digest AI commentary discarded: a number is not in the input, call={}", r.callId());
            return new Interpretation(null, "UNGROUNDED");
        }
        if (all.isEmpty()) {
            return new Interpretation(null, "EMPTY");
        }
        StringBuilder sb = new StringBuilder();
        if (!highlights.isEmpty()) {
            sb.append("Highlights:\n");
            highlights.forEach(h -> sb.append("- ").append(h).append('\n'));
        }
        if (!risks.isEmpty()) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append("Needs attention:\n");
            risks.forEach(h -> sb.append("- ").append(h).append('\n'));
        }
        return new Interpretation(sb.toString().strip(), "OK");
    }

    private static List<String> strings(JsonNode arr) {
        List<String> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                if (n.isString() && !n.asString().isBlank() && out.size() < MAX_POINTS) {
                    out.add(n.asString().strip());
                }
            }
        }
        return out;
    }

    /** 收件人：员工 id 与登录邮箱（只用于本次发送）。 */
    record Recipient(long staffId, String email) {}

    /**
     * 收件人（待定 N3-1 按推荐）：sys_config {@code agent.daily-digest.recipients}（员工 id，逗号分隔）配置了就只发这些人；否则发给所有 ACTIVE、
     * 角色权限含 {@code agent:inbox-all}（或 {@code *}；变更 5-#795 起只有 agent:inbox 的客服类员工不收）的员工，应急账号除外。权限按本地角色判定：PASSPORT 模式下本地角色表冻结（权限来自 Passport
     * 令牌），请改用 sys_config 名单（见 modules/agent/CLAUDE.md）。
     */
    List<Recipient> recipients() {
        String configured = config.getString(RECIPIENTS_KEY, "").strip();
        List<Recipient> out = new ArrayList<>();
        if (!configured.isEmpty()) {
            for (String part : configured.split("[,\\s]+")) {
                if (part.isBlank()) {
                    continue;
                }
                try {
                    AdminAccountApi.AccountView a = accounts.getAccount(Long.parseLong(part.strip()));
                    if ("ACTIVE".equals(a.status())
                            && a.loginEmail() != null
                            && !a.loginEmail().isBlank()) {
                        out.add(new Recipient(a.accountId(), a.loginEmail()));
                    }
                } catch (RuntimeException e) {
                    log.warn(
                            "daily digest: recipient {} skipped, cause={}",
                            part.strip(),
                            e.getClass().getSimpleName());
                }
            }
            return out;
        }
        Set<Long> breakGlass = new HashSet<>();
        accounts.listBreakGlassAccounts().forEach(a -> breakGlass.add(a.accountId()));
        int page = 1;
        while (true) {
            PageResult<AdminAccountApi.AccountView> p = accounts.listAccounts(new PageQuery(page, PageQuery.MAX_SIZE));
            for (AdminAccountApi.AccountView a : p.items()) {
                if ("ACTIVE".equals(a.status())
                        && !breakGlass.contains(a.accountId())
                        && a.loginEmail() != null
                        && !a.loginEmail().isBlank()
                        && a.roles() != null
                        && a.roles().stream()
                                .anyMatch(r -> r.permissions() != null
                                        && (r.permissions().contains(Permissions.AGENT_INBOX_ALL)
                                                || r.permissions().contains("*")))) {
                    out.add(new Recipient(a.accountId(), a.loginEmail()));
                }
            }
            if (p.items().size() < PageQuery.MAX_SIZE || (long) page * PageQuery.MAX_SIZE >= p.total()) {
                break;
            }
            page++;
        }
        return out;
    }
}
