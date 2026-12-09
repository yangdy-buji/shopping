package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.TrafficReportApi.Model;
import com.yuanyuan.analytics.domain.ShortLinks;
import com.yuanyuan.analytics.domain.SourceClassifier;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.AttributedOrder;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.DimCount;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.Dims;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.LinkClicks;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.MarginCandidate;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.MarginTarget;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.PackageRow;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.StatRow;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 流量分析日汇总（平台 SPI 计划 K3 步骤 4，引流页「报表」：汇总每天计算一次，当天按小时滚动）。按业务日（America/Los_Angeles）× 归因模型 ×
 * 来源四元组整日重算 ana_daily_channel_stats（先删后插）：
 *
 * <ul>
 *   <li>clicks：当日短链真人点击，按短链最终跳转地址上的 UTM 归到来源（没有 utm_source 的短链跳转后是直接访问，归 direct / none）；
 *   <li>sessions：当日落地触点数；
 *   <li>orders / revenue：当日支付子单的归因行，orders 为权重和（最后非直接与首次为 1，线性为各触点权重）；
 *   <li>margin：只含已算出毛利的归因行（K3-1：已发货且成本已入账），margin_orders 为其权重和；
 *   <li>new_customers：OrderPaid.isFirstPaidOrderOfAccount 的买家去重数（同一首单父单拆出的多个子单只算一个新客）。
 * </ul>
 *
 * 毛利（{@link #fillMargins}）：子单全部发出后，按包裹号读账本 COGS 凭证（bizType = COGS，借 SELF_COGS），毛利 = 归因收入 − 商品成本，
 * 按归因权重分摊（按分向下取，尾差给最后一行）。出库事件没有成本的包裹（从未按单价入库）毛利保持为空，不把收入当毛利；账本还没入账的下次再算。
 * 不在本模块重算成本（待定 K3-1）。退货冲回的成本与退款不调整毛利（与归因收入同口径：都按支付时的子单金额）。
 */
@Service
public class DailyChannelStatsService {

    private static final Logger log = LoggerFactory.getLogger(DailyChannelStatsService.class);

    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    /** 账本 COGS 凭证的 bizType 与借方科目（settlement PostingRules.COGS / SELF_COGS）。 */
    static final String COGS_BIZ_TYPE = "COGS";

    static final String COGS_ACCOUNT = "SELF_COGS";
    /** 发货后至少等这么久再读账本（结算异步记账）；超过回看期仍算不出的不再扫描。 */
    static final Duration MARGIN_SETTLE = Duration.ofMinutes(10);

    static final Duration MARGIN_LOOKBACK = Duration.ofDays(30);
    static final int MARGIN_BATCH = 500;

    private final AnalyticsReportRepository repo;
    private final LedgerQueryApi ledger;
    private final JsonMapper json;
    private final Clock clock;

    private final TransactionOperations tx;

    DailyChannelStatsService(AnalyticsReportRepository repo, LedgerQueryApi ledger, JsonMapper json, Clock clock) {
        this(repo, ledger, json, clock, TransactionOperations.withoutTransaction());
    }

    @Autowired
    DailyChannelStatsService(
            AnalyticsReportRepository repo,
            LedgerQueryApi ledger,
            JsonMapper json,
            Clock clock,
            PlatformTransactionManager txm) {
        this(repo, ledger, json, clock, new TransactionTemplate(txm));
    }

    private DailyChannelStatsService(
            AnalyticsReportRepository repo,
            LedgerQueryApi ledger,
            JsonMapper json,
            Clock clock,
            TransactionOperations tx) {
        this.repo = repo;
        this.ledger = ledger;
        this.json = json;
        this.clock = clock;
        this.tx = tx;
    }

    /** 当前业务日。 */
    public LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE);
    }

    /** 业务日的 UTC 起点（含）。 */
    public static LocalDateTime startOf(LocalDate day) {
        return LocalDateTime.ofInstant(day.atStartOfDay(BUSINESS_ZONE).toInstant(), ZoneOffset.UTC);
    }

    /**
     * 为已发货子单补算毛利；返回受影响子单的支付业务日（这些日期的汇总需要重算）。
     */
    public Set<LocalDate> fillMargins() {
        Instant now = clock.instant();
        LocalDateTime from = TouchpointService.utc(now.minus(MARGIN_LOOKBACK));
        LocalDateTime to = TouchpointService.utc(now.minus(MARGIN_SETTLE));
        Set<LocalDate> days = new TreeSet<>();
        // 回看期内按游标扫完，每张子单一个事务、失败只记日志（全局 review，变更 iteration-5 #860）：原先整批一个事务、
        // 固定取最早 500 张，成本未知的子单占满批次，一张出错整批回滚
        MarginCandidate after = null;
        while (true) {
            List<MarginCandidate> page = repo.ordersAwaitingMargin(from, to, after, MARGIN_BATCH);
            for (MarginCandidate c : page) {
                try {
                    LocalDate paidDay = tx.execute(s -> fillMargin(c.orderNo()));
                    if (paidDay != null) {
                        days.add(paidDay);
                    }
                } catch (RuntimeException e) {
                    log.error(
                            "margin of order {} failed: {}",
                            c.orderNo(),
                            e.getClass().getSimpleName(),
                            e);
                }
            }
            if (page.size() < MARGIN_BATCH) {
                return days;
            }
            after = page.getLast();
        }
    }

    /** 算出并写入该子单各归因行的毛利；成本未知或未入账返回 null。 */
    LocalDate fillMargin(String orderNo) {
        List<PackageRow> packages = repo.packagesOf(orderNo);
        if (packages.isEmpty() || packages.stream().anyMatch(p -> !p.costExpected())) {
            return null;
        }
        BigDecimal cost = BigDecimal.ZERO;
        for (PackageRow p : packages) {
            BigDecimal c = cogsOf(p.packageNo());
            if (c == null) {
                return null;
            }
            cost = cost.add(c);
        }
        List<MarginTarget> rows = repo.attributionRowsOf(orderNo);
        Map<String, List<MarginTarget>> byModel = new LinkedHashMap<>();
        rows.forEach(
                r -> byModel.computeIfAbsent(r.model(), k -> new ArrayList<>()).add(r));
        for (List<MarginTarget> list : byModel.values()) {
            BigDecimal revenue = list.stream().map(MarginTarget::revenue).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal margin = revenue.subtract(cost);
            BigDecimal allocated = BigDecimal.ZERO;
            for (int i = 0; i < list.size(); i++) {
                MarginTarget r = list.get(i);
                BigDecimal share = i == list.size() - 1
                        ? margin.subtract(allocated)
                        : margin.multiply(r.weight()).setScale(2, RoundingMode.DOWN);
                allocated = allocated.add(share);
                repo.updateMargin(r.id(), share);
            }
        }
        LocalDateTime paidAt = rows.isEmpty() ? null : repo.paidAtOf(orderNo);
        return paidAt == null ? null : LocalDate.ofInstant(paidAt.toInstant(ZoneOffset.UTC), BUSINESS_ZONE);
    }

    /** 包裹的 SELF_COGS 净借方；账本还没有该包裹的 COGS 凭证返回 null。 */
    private BigDecimal cogsOf(String packageNo) {
        List<LedgerQueryApi.JournalView> journals = ledger.journalsByBiz(COGS_BIZ_TYPE, packageNo);
        if (journals == null || journals.isEmpty()) {
            return null;
        }
        BigDecimal net = BigDecimal.ZERO;
        for (LedgerQueryApi.JournalView j : journals) {
            for (LedgerQueryApi.PostingView p : j.postings()) {
                if (COGS_ACCOUNT.equals(p.accountCode())) {
                    net = "D".equals(p.direction())
                            ? net.add(p.amount().amount())
                            : net.subtract(p.amount().amount());
                }
            }
        }
        return net;
    }

    /** 整日重算一个业务日的汇总（三种模型）。 */
    @Transactional
    public int recompute(LocalDate day) {
        LocalDateTime from = startOf(day);
        LocalDateTime to = startOf(day.plusDays(1));
        Map<Dims, Long> sessions = new HashMap<>();
        for (DimCount c : repo.sessions(from, to)) {
            sessions.merge(c.dims(), c.count(), Long::sum);
        }
        Map<Dims, Long> clicks = new HashMap<>();
        for (LinkClicks c : repo.clicks(from, to)) {
            clicks.merge(clickDims(c), c.clicks(), Long::sum);
        }
        Map<String, Map<Dims, Acc>> byModel = new HashMap<>();
        for (AttributedOrder a : repo.attributions(from, to)) {
            byModel.computeIfAbsent(a.model(), k -> new HashMap<>())
                    .computeIfAbsent(a.dims(), k -> new Acc())
                    .add(a);
        }
        List<StatRow> rows = new ArrayList<>();
        for (Model model : Model.values()) {
            Map<Dims, Acc> accs = byModel.getOrDefault(model.name(), Map.of());
            Set<Dims> all = new HashSet<>(sessions.keySet());
            all.addAll(clicks.keySet());
            all.addAll(accs.keySet());
            for (Dims d : all) {
                Acc acc = accs.getOrDefault(d, new Acc());
                rows.add(new StatRow(
                        day,
                        model.name(),
                        d,
                        clicks.getOrDefault(d, 0L),
                        sessions.getOrDefault(d, 0L),
                        acc.orders,
                        acc.revenue,
                        acc.margin,
                        acc.marginOrders,
                        acc.newCustomers.size(),
                        acc.currency));
            }
        }
        repo.replaceDay(day, rows, TouchpointService.utc(clock.instant()));
        return rows.size();
    }

    private Dims clickDims(LinkClicks c) {
        Map<String, String> utm = Map.of();
        if (c.utmJson() != null && !c.utmJson().isBlank()) {
            try {
                utm = json.readValue(c.utmJson(), new TypeReference<LinkedHashMap<String, String>>() {});
            } catch (RuntimeException e) {
                log.warn("analytics short link utm unreadable: id={}", c.shortLinkId());
            }
        }
        Map<String, String> q = query(ShortLinks.resolvedUrl(c.targetUrl(), utm, c.code()));
        String source = SourceClassifier.utm(q.get("utm_source"), SourceClassifier.SOURCE_MAX);
        if (source == null) {
            return new Dims(SourceClassifier.DIRECT, "none", null, null);
        }
        return new Dims(
                source,
                SourceClassifier.utm(q.get("utm_medium"), SourceClassifier.MEDIUM_MAX),
                SourceClassifier.utm(q.get("utm_campaign"), SourceClassifier.CAMPAIGN_MAX),
                SourceClassifier.utm(q.get("utm_content"), SourceClassifier.CONTENT_MAX));
    }

    private static Map<String, String> query(String url) {
        Map<String, String> out = new HashMap<>();
        String raw;
        try {
            raw = URI.create(url).getRawQuery();
        } catch (IllegalArgumentException e) {
            return out;
        }
        if (raw == null) {
            return out;
        }
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8);
            out.putIfAbsent(k, URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    /** 一个来源四元组在一个模型下的累计。 */
    private static final class Acc {
        BigDecimal orders = BigDecimal.ZERO;
        BigDecimal revenue = BigDecimal.ZERO;
        BigDecimal margin;
        BigDecimal marginOrders = BigDecimal.ZERO;
        final Set<Long> newCustomers = new HashSet<>();
        String currency = SiteContext.currencyCode();

        void add(AttributedOrder a) {
            orders = orders.add(a.weight());
            revenue = revenue.add(a.revenue());
            if (a.margin() != null) {
                margin = margin == null ? a.margin() : margin.add(a.margin());
                marginOrders = marginOrders.add(a.weight());
            }
            if (Boolean.TRUE.equals(a.firstOrder()) && a.userId() != null) {
                newCustomers.add(a.userId());
            }
            if (a.currency() != null) {
                currency = a.currency();
            }
        }
    }
}
