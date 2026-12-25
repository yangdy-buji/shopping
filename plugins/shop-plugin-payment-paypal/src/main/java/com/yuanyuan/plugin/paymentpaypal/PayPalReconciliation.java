package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.EventPage;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.SettlementLine;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** PayPal 对账：按日拉交易明细、补拉事件。 */
final class PayPalReconciliation implements ReconciliationPort {

    private static final Logger log = LoggerFactory.getLogger(PayPalReconciliation.class);

    /** 补拉最多翻页数（每页 300 条）。 */
    static final int MAX_EVENT_PAGES = 50;

    /** 事件列表每页条数：PayPal 只接受 1–100（超过回 400 “must be less than or equal to 100”，2026-12-14 staging 实测）。 */
    static final int EVENT_PAGE_SIZE = 100;
    /** 对账翻页上限（每页 500 条）。 */
    static final int MAX_SETTLEMENT_PAGES = 100;

    private static final DateTimeFormatter SEARCH_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxx").withZone(ZoneOffset.UTC);

    /** 事件列表的时间参数：只到整秒。带任何小数秒（3 / 6 / 9 位）PayPal 都回 400（2026-12-25 沙箱实测）。 */
    private static final DateTimeFormatter EVENT_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private final PayPalClient client;
    private final Clock clock;

    PayPalReconciliation(PayPalClient client, Clock clock) {
        this.client = client;
        this.clock = clock;
    }

    /**
     * Transaction Search（GET /v1/reporting/transactions，[day, day + 1) UTC，fields = all，每页 500）。超过翻页上限抛 RETRYABLE，
     * 不用不完整的明细对账。争议结案明细（T1106 扣回、T0114 争议费）按收款号分组，查出争议号后合成一条 DISPUTE 明细（{@link #disputeLines}）。
     */
    @Override
    public SettlementBatch fetchSettlement(CallContext ctx, LocalDate day) {
        String start = SEARCH_TIME.format(day.atStartOfDay(ZoneOffset.UTC).toInstant());
        String end =
                SEARCH_TIME.format(day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        List<SettlementLine> lines = new ArrayList<>();
        Map<String, List<JsonNode>> disputeGroups = new LinkedHashMap<>();
        for (int page = 1; page <= MAX_SETTLEMENT_PAGES; page++) {
            String path = "/v1/reporting/transactions?fields=all&page_size=500&page=" + page + "&start_date="
                    + enc(start) + "&end_date=" + enc(end);
            JsonNode body = client.callOrFail(ctx, "GET", path, null, null);
            for (JsonNode t : body.path("transaction_details")) {
                if (PayPalJson.disputeSettlementCode(t) != null && PayPalJson.referenceId(t) != null) {
                    disputeGroups
                            .computeIfAbsent(PayPalJson.referenceId(t), k -> new ArrayList<>())
                            .add(t);
                    continue;
                }
                SettlementLine l = PayPalJson.settlementLine(t);
                if (l != null) {
                    lines.add(l);
                }
            }
            int total = body.path("total_pages").asInt(1);
            if (page >= total) {
                disputeGroups.forEach((capture, group) -> lines.addAll(disputeLines(ctx, capture, group)));
                return new SettlementBatch(day, lines);
            }
        }
        log.error(
                "paypal settlement for {} exceeds {} pages; refusing to reconcile a partial batch",
                day,
                MAX_SETTLEMENT_PAGES);
        throw SpiException.retryable("paypal settlement exceeds " + MAX_SETTLEMENT_PAGES + " pages");
    }

    /**
     * 一笔收款当天的争议结案明细：按收款号查争议（GET /v1/customer/disputes?disputed_transaction_id=）选出正式争议，合成 DISPUTE 明细；
     * 查不到、选不出唯一的或只有争议费时，逐笔按普通明细记（ADJUSTMENT 进待办）。查询失败不让整批对账失败，同样退回普通明细。
     */
    List<SettlementLine> disputeLines(CallContext ctx, String captureId, List<JsonNode> group) {
        Money reversed = null;
        for (JsonNode t : group) {
            if ("T1106".equals(PayPalJson.disputeSettlementCode(t))) {
                reversed = PayPalJson.money(t.path("transaction_info").path("transaction_amount"));
            }
        }
        SettlementLine merged = null;
        if (reversed != null) {
            try {
                JsonNode list = client.callOrFail(
                        ctx, "GET", "/v1/customer/disputes?disputed_transaction_id=" + enc(captureId), null, null);
                String disputeId = PayPalJson.pickDispute(list, reversed);
                merged = disputeId == null ? null : PayPalJson.disputeLine(disputeId, group);
                if (disputeId == null) {
                    log.warn("paypal settlement: no unique dispute for reversed capture {}", captureId);
                }
            } catch (SpiException e) {
                log.warn("paypal settlement: dispute lookup for capture {} failed: {}", captureId, e.kind());
            }
        }
        if (merged != null) {
            return List.of(merged);
        }
        List<SettlementLine> plain = new ArrayList<>();
        for (JsonNode t : group) {
            SettlementLine l = PayPalJson.settlementLine(t);
            if (l != null) {
                plain.add(l);
            }
        }
        return plain;
    }

    @Override
    public EventPage listEvents(CallContext ctx, Instant since) {
        List<PaymentEvent> out = new ArrayList<>();
        // 截止时间取下一秒：截到整秒会漏掉当前这一秒内的事件；略晚于当前时间 PayPal 可以接受（沙箱实测）
        String path = "/v1/notifications/webhooks-events?page_size=" + EVENT_PAGE_SIZE + "&start_time="
                + EVENT_TIME.format(since) + "&end_time="
                + EVENT_TIME.format(clock.instant().plusSeconds(1));
        boolean more = false;
        for (int page = 0; page < MAX_EVENT_PAGES && path != null; page++) {
            JsonNode body = client.callOrFail(ctx, "GET", path, null, null);
            for (JsonNode evt : body.path("events")) {
                ParsedWebhook p = PayPalJson.event(evt);
                if (p.event() != null) {
                    out.add(p.event());
                }
            }
            path = nextLink(body);
            more = path != null;
        }
        if (more) {
            log.error(
                    "paypal event backfill truncated at {} pages ({} events) since {}",
                    MAX_EVENT_PAGES,
                    out.size(),
                    since);
        }
        return new EventPage(out, more);
    }

    /** next 链接只取路径与查询串，按连接的 base URL 请求（不跟随渠道给出的主机）。 */
    static String nextLink(JsonNode body) {
        for (JsonNode l : body.path("links")) {
            if ("next".equals(PayPalJson.text(l, "rel")) && PayPalJson.text(l, "href") != null) {
                URI u = URI.create(PayPalJson.text(l, "href"));
                return u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
            }
        }
        return null;
    }

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
