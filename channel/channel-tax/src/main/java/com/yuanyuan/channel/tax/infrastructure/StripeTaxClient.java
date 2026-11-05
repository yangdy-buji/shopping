package com.yuanyuan.channel.tax.infrastructure;

import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stripe Tax REST 适配（POST /v1/tax/calculations、/v1/tax/transactions/create_from_calculation、create_reversal 与 line_items 列表）。
 * 超时 3 秒、重试 1 次（非功能与安全基线 §4 韧性矩阵）；写操作带 Idempotency-Key，重试安全。金额以分（最小货币单位）收发。
 * 地址只出现在请求体中，不写日志；日志只记分组键、计算 ID 与 Stripe 错误代码。
 */
public class StripeTaxClient {

    private static final Logger log = LoggerFactory.getLogger(StripeTaxClient.class);
    static final String RETAIL_DELIVERY_FEE = "retail_delivery_fee";
    private static final String INCONSISTENT = "inconsistent_response";

    private final RestClient http;
    private final JsonMapper json;
    private final int retries;
    private final ChannelCircuitBreaker breaker;

    public StripeTaxClient(RestClient http, JsonMapper json, int retries) {
        this(http, json, retries, null);
    }

    /** @param breaker 熔断，可为空（单测不验证熔断时）。 */
    public StripeTaxClient(RestClient http, JsonMapper json, int retries, ChannelCircuitBreaker breaker) {
        this.http = http;
        this.json = json;
        this.retries = retries;
        this.breaker = breaker;
    }

    /**
     * Stripe Tax 熔断（非功能与安全基线 §4，变更 iteration-5 #450）。打开时抛 status = 0 的 StripeApiException，调用方现有分支不变：
     * 计价走备用税率（estimated），提交与冲回抛 CHANNEL_TAX_UNAVAILABLE 由事件发布登记重试。引擎响应不一致不算渠道不可用（请求是通的，打开也救不了）。
     */
    public static ChannelCircuitBreaker breaker(ChannelCircuitBreaker.Settings settings, MeterRegistry meters) {
        return new ChannelCircuitBreaker(
                "stripe-tax",
                settings,
                e -> e instanceof StripeApiException s && s.unavailable() && !INCONSISTENT.equals(s.type()),
                () -> new StripeApiException(0, "circuit_open", null, "circuit open", null),
                meters);
    }

    private <T> T guarded(Supplier<T> request) {
        return breaker == null ? request.get() : breaker.call(request);
    }

    /** 一次已提交的税务交易：冲回时按 reference 找 original_line_item。 */
    public record Transaction(String id, List<TransactionLine> lines, Money shippingAmount, Money shippingTax) {}

    /** amount / amountTax 为正数（交易）。 */
    public record TransactionLine(String reference, String lineItemId, Money amount, Money amountTax) {}

    /** 冲回行：金额为正数，请求时取负。 */
    public record ReversalLine(String originalLineItem, String reference, Money amount, Money amountTax) {}

    /**
     * 一个分组算一次。响应须逐行覆盖请求的 lineRef，且“行税 + 运费税 + 零售配送费 = tax_amount_exclusive”，否则视为引擎响应异常
     * （抛 status = 0 的 StripeApiException，由调用方降级）。零售配送费以规则表为准（变更 #54），这里只用于对账。
     */
    public GroupTax calculate(TaxRequest request, TaxGroup group) {
        return guarded(() -> doCalculate(request, group));
    }

    private GroupTax doCalculate(TaxRequest request, TaxGroup group) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("currency", request.currency().toLowerCase(Locale.ROOT));
        for (int i = 0; i < group.lines().size(); i++) {
            TaxLine l = group.lines().get(i);
            String p = "line_items[" + i + "]";
            Money net = l.discount() == null ? l.amount() : l.amount().minus(l.discount());
            form.add(p + "[amount]", String.valueOf(cents(net.isNegative() ? Money.zero() : net)));
            form.add(p + "[reference]", l.lineRef());
            form.add(p + "[tax_behavior]", "exclusive");
            if (l.quantity() != null && l.quantity().isWhole() && l.quantity().isPositive()) {
                form.add(p + "[quantity]", l.quantity().toString());
            }
            if (l.taxCode() != null && !l.taxCode().isBlank()) {
                form.add(p + "[tax_code]", l.taxCode());
            }
        }
        address(form, "customer_details[address]", request.shipTo());
        form.add("customer_details[address_source]", "shipping");
        if (group.shipFrom() != null) {
            address(form, "ship_from_details[address]", group.shipFrom());
        }
        if (group.freightAmount() != null && group.freightAmount().isPositive()) {
            form.add("shipping_cost[amount]", String.valueOf(cents(group.freightAmount())));
            form.add("shipping_cost[tax_behavior]", "exclusive");
        }
        form.add("expand[]", "line_items");
        JsonNode calc = post("/v1/tax/calculations", form, null);
        String id = calc.path("id").asString("");
        List<JsonNode> items = allItems(calc.path("line_items"), "/v1/tax/calculations/" + id + "/line_items");

        Map<String, Money> byLine = new LinkedHashMap<>();
        Money sum = Money.zero();
        for (JsonNode item : items) {
            Money tax = money(item.path("amount_tax").asLong(0));
            byLine.put(item.path("reference").asString(""), tax);
            sum = sum.plus(tax);
        }
        Set<String> expected = new HashSet<>();
        group.lines().forEach(l -> expected.add(l.lineRef()));
        if (!byLine.keySet().equals(expected)) {
            throw inconsistent(group, id, "line references do not match");
        }
        Money freightTax = money(calc.path("shipping_cost").path("amount_tax").asLong(0));
        Money fees = Money.zero();
        for (JsonNode b : calc.path("tax_breakdown")) {
            if (RETAIL_DELIVERY_FEE.equals(
                    b.path("tax_rate_details").path("tax_type").asString(""))) {
                fees = fees.plus(money(b.path("amount").asLong(0)));
            }
        }
        Money exclusive = money(calc.path("tax_amount_exclusive").asLong(0));
        if (sum.plus(freightTax).plus(fees).compareTo(exclusive) != 0) {
            throw inconsistent(group, id, "tax total mismatch");
        }
        if (fees.isPositive()) {
            log.info(
                    "stripe tax returned retail delivery fee, rule table is used instead: group={}, calculation={}",
                    group.groupKey(),
                    id);
        }
        long expires = calc.path("expires_at").asLong(0);
        return new GroupTax(
                group.groupKey(),
                id,
                byLine,
                freightTax,
                Map.of(),
                false,
                expires == 0 ? null : Instant.ofEpochSecond(expires));
    }

    /** 把计算提交为税务交易；幂等键 commit-{calculationId}。 */
    public Transaction createTransaction(String calculationId, String reference) {
        return guarded(() -> doCreateTransaction(calculationId, reference));
    }

    private Transaction doCreateTransaction(String calculationId, String reference) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("calculation", calculationId);
        form.add("reference", reference);
        form.add("expand[]", "line_items");
        JsonNode txn = post("/v1/tax/transactions/create_from_calculation", form, "commit-" + calculationId);
        String id = txn.path("id").asString("");
        List<TransactionLine> lines = new ArrayList<>();
        for (JsonNode item : allItems(txn.path("line_items"), "/v1/tax/transactions/" + id + "/line_items")) {
            lines.add(new TransactionLine(
                    item.path("reference").asString(""),
                    item.path("id").asString(""),
                    money(item.path("amount").asLong(0)),
                    money(item.path("amount_tax").asLong(0))));
        }
        JsonNode ship = txn.path("shipping_cost");
        return new Transaction(
                id,
                lines,
                money(ship.path("amount").asLong(0)),
                money(ship.path("amount_tax").asLong(0)));
    }

    /**
     * 冲回：full 冲回整笔（含零售配送费）；partial 按行与运费冲回。幂等键 reverse-{reference}。
     *
     * @return 冲回交易 ID
     */
    public String createReversal(
            String originalTransaction,
            String reference,
            boolean full,
            List<ReversalLine> lines,
            Money shippingAmount,
            Money shippingTax) {
        return guarded(
                () -> doCreateReversal(originalTransaction, reference, full, lines, shippingAmount, shippingTax));
    }

    private String doCreateReversal(
            String originalTransaction,
            String reference,
            boolean full,
            List<ReversalLine> lines,
            Money shippingAmount,
            Money shippingTax) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("mode", full ? "full" : "partial");
        form.add("original_transaction", originalTransaction);
        form.add("reference", reference);
        if (!full) {
            for (int i = 0; i < lines.size(); i++) {
                ReversalLine l = lines.get(i);
                String p = "line_items[" + i + "]";
                form.add(p + "[original_line_item]", l.originalLineItem());
                form.add(p + "[reference]", l.reference());
                form.add(p + "[amount]", String.valueOf(-cents(l.amount())));
                form.add(p + "[amount_tax]", String.valueOf(-cents(l.amountTax())));
            }
            if (shippingAmount != null && (shippingAmount.isPositive() || shippingTax.isPositive())) {
                form.add("shipping_cost[amount]", String.valueOf(-cents(shippingAmount)));
                form.add("shipping_cost[amount_tax]", String.valueOf(-cents(shippingTax)));
            }
        }
        return post("/v1/tax/transactions/create_reversal", form, "reverse-" + reference)
                .path("id")
                .asString("");
    }

    private List<JsonNode> allItems(JsonNode list, String path) {
        List<JsonNode> items = new ArrayList<>();
        list.path("data").forEach(items::add);
        if (!list.path("has_more").asBoolean(false)) {
            return items;
        }
        // 展开的子列表只带前 10 条：改用列表接口分页取全
        items.clear();
        String after = null;
        boolean more = true;
        while (more) {
            String uri = path + "?limit=100" + (after == null ? "" : "&starting_after=" + after);
            JsonNode page = call(() -> http.get().uri(uri).retrieve().body(String.class));
            for (JsonNode item : page.path("data")) {
                items.add(item);
                after = item.path("id").asString("");
            }
            more = page.path("has_more").asBoolean(false) && page.path("data").size() > 0;
        }
        return items;
    }

    private JsonNode post(String path, MultiValueMap<String, String> form, String idempotencyKey) {
        return call(() -> {
            RestClient.RequestBodySpec req = http.post().uri(path).contentType(MediaType.APPLICATION_FORM_URLENCODED);
            if (idempotencyKey != null) {
                req = req.header("Idempotency-Key", idempotencyKey);
            }
            return req.body(form).retrieve().body(String.class);
        });
    }

    private JsonNode call(Supplier<String> request) {
        StripeApiException last = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                return parse(request.get());
            } catch (RestClientResponseException e) {
                last = toException(e);
            } catch (ResourceAccessException e) {
                last = new StripeApiException(0, "network", null, e.getClass().getSimpleName(), e);
            } catch (StripeApiException e) {
                last = e;
            }
            if (!last.unavailable() || last.status() == 401 || last.status() == 403) {
                throw last;
            }
            log.warn("stripe tax call failed, attempt {}: {}", attempt + 1, last.getMessage());
        }
        throw last;
    }

    /** 2xx 但响应体为空或不是 JSON（网关异常）：结果未知，按网络错误处理（重试带同一幂等键，计价走降级；变更 iteration-5 #452）。 */
    private JsonNode parse(String body) {
        JsonNode node = null;
        try {
            node = body == null || body.isBlank() ? null : json.readTree(body);
        } catch (JacksonException e) {
            log.debug("stripe tax response is not json: {}", e.getClass().getSimpleName());
        }
        if (node == null || !node.isObject()) {
            throw new StripeApiException(0, "malformed_response", null, "empty or malformed response", null);
        }
        return node;
    }

    private StripeApiException toException(RestClientResponseException e) {
        String type = null;
        String code = null;
        String message = "";
        try {
            JsonNode err = json.readTree(e.getResponseBodyAsString()).path("error");
            type = err.path("type").asString(null);
            code = err.path("code").asString(null);
            message = err.path("message").asString("");
        } catch (RuntimeException ignored) {
            // 非 JSON 响应体（如网关错误页）
        }
        return new StripeApiException(e.getStatusCode().value(), type, code, message, e);
    }

    private static StripeApiException inconsistent(TaxGroup group, String id, String reason) {
        return new StripeApiException(
                0,
                INCONSISTENT,
                null,
                reason + " (group=" + group.groupKey() + ", calculation=" + id + ")",
                null);
    }

    private static void address(MultiValueMap<String, String> form, String prefix, TaxAddress a) {
        put(form, prefix + "[line1]", a.line1());
        put(form, prefix + "[line2]", a.line2());
        put(form, prefix + "[city]", a.city());
        put(form, prefix + "[state]", a.state());
        put(form, prefix + "[postal_code]", a.zip());
        put(form, prefix + "[country]", a.country() == null ? "US" : a.country());
    }

    private static void put(MultiValueMap<String, String> form, String key, String value) {
        if (value != null && !value.isBlank()) {
            form.add(key, value);
        }
    }

    static long cents(Money m) {
        return m.amount().movePointRight(2).longValueExact();
    }

    static Money money(long cents) {
        return Money.usd(BigDecimal.valueOf(cents, 2));
    }
}
