package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.QuotePort;
import com.yuanyuan.spi.supply.QuoteRequest;
import com.yuanyuan.spi.supply.ShippingQuote;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 运费试算（{@code logistic/freightCalculate}，10 积分）：发货国缺省 US；{@code logisticAging} "2-5" 解析为最快 / 最慢天数；运费取
 * totalPostageFee（没有时 logisticPrice）。连接参数 {@code logistic-name} 非空时只返回该方式（S3c）。同一连接、同一请求（目的国、州、邮编前 3 位、变体与数量）按 6 小时缓存在进程内（最多 500 条）。
 */
final class CjQuotePort implements QuotePort {

    static final Duration TTL = Duration.ofHours(6);
    static final int MAX_ENTRIES = 500;
    private static final Pattern AGING = Pattern.compile("(\\d+)\\s*(?:-\\s*(\\d+))?");

    private final CjHttp http;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(List<ShippingQuote> quotes, Instant until) {}

    CjQuotePort(CjHttp http) {
        this.http = http;
    }

    @Override
    public List<ShippingQuote> quoteShipping(CallContext ctx, QuoteRequest request) {
        List<ShippingQuote> all = quote(
                http.session(ctx),
                request.shipFromCountry().isBlank() ? "US" : request.shipFromCountry(),
                request.destCountry(),
                request.destState(),
                request.destPostalCode(),
                request.lines());
        // 连接固定了物流方式（logistic-name）时只报该方式：核心按报价选方式并指定给下单（S3c，platform-spi #348），固定值才不会被绕过
        Optional<String> pinned = PluginSettings.nonBlank(ctx, "logistic-name");
        return pinned.map(name ->
                        all.stream().filter(q -> q.optionCode().equals(name)).toList())
                .orElse(all);
    }

    List<ShippingQuote> quote(
            CjHttp.Session s, String from, String country, String state, String zip, List<PurchaseLine> lines) {
        String key = s.ctx.connection().connectionId() + "|" + from + "|" + country + "|" + state + "|"
                + (zip == null ? "" : zip.substring(0, Math.min(3, zip.length()))) + "|"
                + lines.stream()
                        .map(l -> l.sourceVariantId() + "x" + l.quantity())
                        .sorted()
                        .collect(Collectors.joining(","));
        Instant now = Instant.now(s.ctx.clock());
        Cached c = cache.get(key);
        if (c != null && c.until().isAfter(now)) {
            return c.quotes();
        }
        ObjectNode body = CjCodec.object()
                .put("startCountryCode", from)
                .put("endCountryCode", country)
                .put("zip", zip == null ? "" : zip);
        var products = body.putArray("products");
        for (PurchaseLine l : lines) {
            products.addObject().put("vid", l.sourceVariantId()).put("quantity", l.quantity());
        }
        JsonNode d = s.require(
                s.post("freightCalculate", "logistic/freightCalculate", body, 10, false), "freightCalculate", false);
        List<ShippingQuote> out = new ArrayList<>();
        for (JsonNode q : CjCodec.list(d)) {
            String name = CjCodec.text(q, "logisticName");
            if (name == null) {
                continue;
            }
            var cost = CjCodec.usd(q, "totalPostageFee");
            if (cost == null) {
                cost = CjCodec.usdOrZero(q, "logisticPrice");
            }
            int[] days = aging(CjCodec.text(q, "logisticAging"));
            Map<String, String> attrs = new LinkedHashMap<>();
            putIf(attrs, "logisticAging", CjCodec.text(q, "logisticAging"));
            putIf(attrs, "taxesFee", CjCodec.text(q, "taxesFee"));
            putIf(attrs, "clearanceOperationFee", CjCodec.text(q, "clearanceOperationFee"));
            out.add(new ShippingQuote(name, name, cost, days[0], days[1], attrs));
        }
        if (cache.size() >= MAX_ENTRIES) {
            cache.clear();
        }
        cache.put(key, new Cached(List.copyOf(out), now.plus(TTL)));
        return out;
    }

    /** "2-5" → [2, 5]；"7" → [7, 7]；认不出 → [0, 30]。 */
    static int[] aging(String s) {
        if (s == null) {
            return new int[] {0, 30};
        }
        Matcher m = AGING.matcher(s);
        if (!m.find()) {
            return new int[] {0, 30};
        }
        int min = Integer.parseInt(m.group(1));
        int max = m.group(2) == null ? min : Integer.parseInt(m.group(2));
        return new int[] {Math.min(min, max), Math.max(min, max)};
    }

    private static void putIf(Map<String, String> m, String k, String v) {
        if (v != null) {
            m.put(k, v);
        }
    }
}
