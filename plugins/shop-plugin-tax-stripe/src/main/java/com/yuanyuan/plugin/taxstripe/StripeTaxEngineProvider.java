package com.yuanyuan.plugin.taxstripe;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.tax.CalculationPort;
import com.yuanyuan.spi.tax.TaxCalculation;
import com.yuanyuan.spi.tax.TaxCalculationLine;
import com.yuanyuan.spi.tax.TaxCalculationRequest;
import com.yuanyuan.spi.tax.TaxCapability;
import com.yuanyuan.spi.tax.TaxEngineProvider;
import com.yuanyuan.spi.tax.TaxReasons;
import com.yuanyuan.spi.tax.TaxReversal;
import com.yuanyuan.spi.tax.TaxReversalLine;
import com.yuanyuan.spi.tax.TaxReversalRequest;
import com.yuanyuan.spi.tax.TaxTransaction;
import com.yuanyuan.spi.tax.TaxTransactionLine;
import com.yuanyuan.spi.tax.TransactionPort;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stripe Tax 接入包（平台 SPI 计划 M4）：从平台 {@code channel-tax} 的 {@code StripeTaxClient} 移植，请求形态逐项不变——
 * POST /v1/tax/calculations、/v1/tax/transactions/create_from_calculation、create_reversal，GET 交易与计算的 line_items 分页；
 * 金额以分收发；写操作的 Idempotency-Key 由平台给（{@code commit-<calculationId>}、{@code reverse-<冲回单号>-<被冲回交易>}）。
 *
 * <ul>
 *   <li>HTTP 用 JDK {@link HttpClient}，固定 HTTP/1.1（dev / 测试指向明文 stripe-mock，默认 HTTP_2 会发 h2c 升级，iteration-5 #591）；
 *       超时取连接参数 {@code timeout}（缺省 1.5 秒，连接与读取各一次），网络错误、超时、429、5xx、2xx 空响应或非 JSON 重试
 *       {@code retries} 次（缺省 1，带同一幂等键），401 / 403 与其余 4xx 不重试。
 *   <li>错误分类（契约 {@link TaxReasons}）：网络错误、5xx、空响应 → RETRYABLE；超时 → UNKNOWN_OUTCOME；429 → RATE_LIMITED；
 *       401 / 403 → AUTH_FAILED；地址无法定位 → BUSINESS_REJECTED(ADDRESS_INVALID)；计算过期或对象不存在 → INVALID_REQUEST(NOT_FOUND)；
 *       其余 4xx → INVALID_REQUEST；行或合计对不上 → INVALID_REQUEST(inconsistent_response)。
 *   <li>地址只出现在请求体里，不写日志；日志与异常消息只有分组键、计算 / 交易 id 与 Stripe 的错误类型、代码。
 *   <li>连接：凭证 {@code apiKey}；参数 {@code base-url}（缺省 https://api.stripe.com）、{@code timeout}（ISO-8601 如 {@code PT1.5S}，或毫秒数）、
 *       {@code retries}。
 * </ul>
 */
public class StripeTaxEngineProvider implements TaxEngineProvider {

    private static final Logger log = LoggerFactory.getLogger(StripeTaxEngineProvider.class);

    /** 提供方 code（= 运行时熔断名，与旧渠道名一致）。 */
    public static final String CODE = "stripe-tax";

    static final String RETAIL_DELIVERY_FEE = "retail_delivery_fee";
    static final Duration DEFAULT_TIMEOUT = Duration.ofMillis(1500);

    static final Set<String> CAPABILITIES =
            Stream.of(TaxCapability.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());

    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<Duration, HttpClient> clients = new ConcurrentHashMap<>();
    private final Calculations calculations = new Calculations();
    private final Transactions transactions = new Transactions();

    /** ServiceLoader 用的无参构造。 */
    public StripeTaxEngineProvider() {
        this(Clock.systemUTC());
    }

    StripeTaxEngineProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Stripe Tax", "1.0", CAPABILITIES);
    }

    /** 只看本连接的密钥是否配置（不访问 Stripe）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return ctx.credentials().get("apiKey").filter(s -> !s.isBlank()).isPresent()
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("apiKey missing", clock.instant());
    }

    @Override
    public CalculationPort calculations() {
        return calculations;
    }

    @Override
    public Optional<TransactionPort> transactions() {
        return Optional.of(transactions);
    }

    // ---------------------------------------------------------------- 计算

    private final class Calculations implements CalculationPort {

        /**
         * 一个分组算一次。响应须逐行覆盖请求的行键，且「行税 + 运费税 + 零售配送费 = tax_amount_exclusive」，否则视为响应不一致
         * （零售配送费以平台规则表为准，这里只用于对账）。
         */
        @Override
        public TaxCalculation calculate(CallContext ctx, TaxCalculationRequest request) {
            Form form = new Form();
            form.add("currency", request.currency().toLowerCase(Locale.ROOT));
            for (int i = 0; i < request.lines().size(); i++) {
                TaxCalculationLine l = request.lines().get(i);
                String p = "line_items[" + i + "]";
                Money amount = l.amount() == null || l.amount().isNegative() ? Money.zero() : l.amount();
                form.add(p + "[amount]", String.valueOf(cents(amount)));
                form.add(p + "[reference]", l.lineRef());
                form.add(p + "[tax_behavior]", "exclusive");
                if (l.quantity() != null
                        && l.quantity().isWhole()
                        && l.quantity().isPositive()) {
                    form.add(p + "[quantity]", l.quantity().toString());
                }
                if (l.taxCode() != null && !l.taxCode().isBlank()) {
                    form.add(p + "[tax_code]", l.taxCode());
                }
            }
            address(form, "customer_details[address]", request.shipTo());
            form.add("customer_details[address_source]", "shipping");
            if (request.shipFrom() != null) {
                address(form, "ship_from_details[address]", request.shipFrom());
            }
            if (request.shipping() != null && request.shipping().isPositive()) {
                form.add("shipping_cost[amount]", String.valueOf(cents(request.shipping())));
                form.add("shipping_cost[tax_behavior]", "exclusive");
            }
            form.add("expand[]", "line_items");
            JsonNode calc = post(ctx, "/v1/tax/calculations", form, null);
            String id = calc.path("id").asString("");
            List<JsonNode> items = allItems(ctx, calc.path("line_items"), "/v1/tax/calculations/" + id + "/line_items");

            Map<String, Money> byLine = new LinkedHashMap<>();
            Money sum = Money.zero();
            for (JsonNode item : items) {
                Money tax = money(item.path("amount_tax").asLong(0));
                byLine.put(item.path("reference").asString(""), tax);
                sum = sum.plus(tax);
            }
            Set<String> expected = new HashSet<>();
            request.lines().forEach(l -> expected.add(l.lineRef()));
            if (!byLine.keySet().equals(expected)) {
                throw inconsistent(request.groupKey(), id, "line references do not match");
            }
            Money freightTax =
                    money(calc.path("shipping_cost").path("amount_tax").asLong(0));
            Money fees = Money.zero();
            for (JsonNode b : calc.path("tax_breakdown")) {
                if (RETAIL_DELIVERY_FEE.equals(
                        b.path("tax_rate_details").path("tax_type").asString(""))) {
                    fees = fees.plus(money(b.path("amount").asLong(0)));
                }
            }
            Money exclusive = money(calc.path("tax_amount_exclusive").asLong(0));
            if (sum.plus(freightTax).plus(fees).compareTo(exclusive) != 0) {
                throw inconsistent(request.groupKey(), id, "tax total mismatch");
            }
            if (fees.isPositive()) {
                log.info(
                        "stripe tax returned retail delivery fee, rule table is used instead: group={}, calculation={}",
                        request.groupKey(),
                        id);
            }
            long expires = calc.path("expires_at").asLong(0);
            return new TaxCalculation(id, byLine, freightTax, expires == 0 ? null : Instant.ofEpochSecond(expires));
        }
    }

    // ---------------------------------------------------------------- 交易

    private final class Transactions implements TransactionPort {

        @Override
        public TaxTransaction createFromCalculation(
                CallContext ctx, String calculationId, String reference, String idempotencyKey) {
            Form form = new Form();
            form.add("calculation", calculationId);
            form.add("reference", reference);
            form.add("expand[]", "line_items");
            JsonNode txn = post(ctx, "/v1/tax/transactions/create_from_calculation", form, idempotencyKey);
            String id = txn.path("id").asString("");
            List<TaxTransactionLine> lines = new ArrayList<>();
            for (JsonNode item : allItems(ctx, txn.path("line_items"), "/v1/tax/transactions/" + id + "/line_items")) {
                lines.add(line(item));
            }
            JsonNode ship = txn.path("shipping_cost");
            return new TaxTransaction(
                    id,
                    lines,
                    money(ship.path("amount").asLong(0)),
                    money(ship.path("amount_tax").asLong(0)));
        }

        /** full 冲回整笔（含零售配送费）；partial 按行与运费冲回，金额取负。 */
        @Override
        public TaxReversal reverse(CallContext ctx, TaxReversalRequest request) {
            Form form = new Form();
            form.add("mode", request.full() ? "full" : "partial");
            form.add("original_transaction", request.transactionId());
            form.add("reference", request.reference());
            if (!request.full()) {
                for (int i = 0; i < request.lines().size(); i++) {
                    TaxReversalLine l = request.lines().get(i);
                    String p = "line_items[" + i + "]";
                    form.add(p + "[original_line_item]", l.providerLineId());
                    form.add(p + "[reference]", l.lineRef());
                    form.add(p + "[amount]", String.valueOf(-cents(l.amount())));
                    form.add(p + "[amount_tax]", String.valueOf(-cents(l.taxAmount())));
                }
                Money shipAmount = request.shippingAmount();
                Money shipTax = request.shippingTax() == null ? Money.zero() : request.shippingTax();
                if (shipAmount != null && (shipAmount.isPositive() || shipTax.isPositive())) {
                    form.add("shipping_cost[amount]", String.valueOf(-cents(shipAmount)));
                    form.add("shipping_cost[amount_tax]", String.valueOf(-cents(shipTax)));
                }
            }
            String id = post(ctx, "/v1/tax/transactions/create_reversal", form, request.idempotencyKey())
                    .path("id")
                    .asString("");
            return new TaxReversal(id);
        }

        @Override
        public List<TaxTransactionLine> lineItems(CallContext ctx, String transactionId) {
            List<TaxTransactionLine> lines = new ArrayList<>();
            for (JsonNode item : pages(ctx, "/v1/tax/transactions/" + transactionId + "/line_items")) {
                lines.add(line(item));
            }
            return lines;
        }
    }

    private static TaxTransactionLine line(JsonNode item) {
        return new TaxTransactionLine(
                item.path("id").asString(""),
                item.path("reference").asString(""),
                money(item.path("amount").asLong(0)),
                money(item.path("amount_tax").asLong(0)));
    }

    // ---------------------------------------------------------------- HTTP

    /** 展开的子列表只带前 10 条：has_more 时改用列表接口分页取全。 */
    private List<JsonNode> allItems(CallContext ctx, JsonNode list, String path) {
        List<JsonNode> items = new ArrayList<>();
        list.path("data").forEach(items::add);
        if (!list.path("has_more").asBoolean(false)) {
            return items;
        }
        return pages(ctx, path);
    }

    private List<JsonNode> pages(CallContext ctx, String path) {
        List<JsonNode> items = new ArrayList<>();
        String after = null;
        boolean more = true;
        while (more) {
            String uri = path + "?limit=100" + (after == null ? "" : "&starting_after=" + after);
            JsonNode page = call(ctx, uri, null, null);
            for (JsonNode item : page.path("data")) {
                items.add(item);
                after = item.path("id").asString("");
            }
            more = page.path("has_more").asBoolean(false) && page.path("data").size() > 0;
        }
        return items;
    }

    private JsonNode post(CallContext ctx, String path, Form form, String idempotencyKey) {
        return call(ctx, path, form, idempotencyKey);
    }

    /** 一次 Stripe 调用（含重试）。{@code form} 为空时是 GET。 */
    private JsonNode call(CallContext ctx, String path, Form form, String idempotencyKey) {
        String apiKey = ctx.credentials()
                .get("apiKey")
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("stripe tax apiKey is not configured"));
        Duration timeout = timeout(ctx);
        int retries = (int) longSetting(ctx, "retries", 1);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + path))
                .timeout(timeout)
                .header("Authorization", "Bearer " + apiKey)
                .header("Accept", "application/json");
        if (form == null) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/x-www-form-urlencoded");
            if (idempotencyKey != null) {
                builder.header("Idempotency-Key", idempotencyKey);
            }
            builder.POST(HttpRequest.BodyPublishers.ofString(form.encode(), StandardCharsets.UTF_8));
        }
        HttpRequest request = builder.build();
        Failure last = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                HttpResponse<String> res =
                        http(timeout).send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (res.statusCode() >= 200 && res.statusCode() < 300) {
                    JsonNode node = parse(res.body());
                    if (node != null) {
                        return node;
                    }
                    last = new Failure(0, "malformed_response", null, "empty or malformed response", false);
                } else {
                    last = error(res.statusCode(), res.body());
                }
            } catch (HttpTimeoutException e) {
                last = new Failure(0, "network", null, e.getClass().getSimpleName(), true);
            } catch (IOException e) {
                last = new Failure(0, "network", null, e.getClass().getSimpleName(), false);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw SpiException.unknownOutcome("stripe tax call interrupted", e);
            }
            if (!last.unavailable() || last.status() == 401 || last.status() == 403) {
                break;
            }
            log.warn("stripe tax call failed, attempt {}: {}", attempt + 1, last.message());
        }
        throw last.toSpiException();
    }

    private HttpClient http(Duration timeout) {
        return clients.computeIfAbsent(
                timeout,
                t -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(t)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    /** 2xx 但响应体为空或不是 JSON 对象（网关异常）：按网络错误处理（重试带同一幂等键，iteration-5 #452）。 */
    private JsonNode parse(String body) {
        try {
            JsonNode node = body == null || body.isBlank() ? null : json.readTree(body);
            return node != null && node.isObject() ? node : null;
        } catch (JacksonException e) {
            log.debug("stripe tax response is not json: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private Failure error(int status, String body) {
        String type = null;
        String code = null;
        String message = "";
        try {
            JsonNode err = json.readTree(body == null ? "" : body).path("error");
            type = err.path("type").asString(null);
            code = err.path("code").asString(null);
            message = err.path("message").asString("");
        } catch (RuntimeException ignored) {
            // 非 JSON 响应体（如网关错误页）
        }
        return new Failure(status, type, code, message, false);
    }

    /**
     * 一次失败（status = 0 为网络错误、超时或空响应）。消息只含 Stripe 的错误类型与代码，不含请求内容。
     *
     * @param timeout 读或连接超时（请求可能已经到达 Stripe）
     */
    record Failure(int status, String type, String code, String message, boolean timeout) {

        /** 不可用（网络、超时、限流、5xx、鉴权失败）：可重试的在重试用尽后才抛出。 */
        boolean unavailable() {
            return status == 0 || status == 401 || status == 403 || status == 429 || status >= 500;
        }

        boolean addressInvalid() {
            return code != null && (code.endsWith("location_invalid") || code.endsWith("address_invalid"));
        }

        boolean resourceMissing() {
            return status == 404 || "resource_missing".equals(code);
        }

        SpiException toSpiException() {
            String text = "stripe tax " + status + " " + type + "/" + code + ": " + message;
            if (status == 0) {
                return timeout ? SpiException.unknownOutcome(text, null) : SpiException.retryable(text);
            }
            if (addressInvalid()) {
                return SpiException.businessRejected(TaxReasons.ADDRESS_INVALID, text);
            }
            if (status == 401 || status == 403) {
                return SpiException.authFailed(text);
            }
            if (status == 429) {
                return SpiException.rateLimited(text, null);
            }
            if (status >= 500) {
                return SpiException.retryable(text);
            }
            if (resourceMissing()) {
                return SpiException.invalidRequest(TaxReasons.NOT_FOUND, text);
            }
            return SpiException.invalidRequest(text);
        }
    }

    private static SpiException inconsistent(String group, String id, String reason) {
        return SpiException.invalidRequest(
                TaxReasons.INCONSISTENT_RESPONSE, reason + " (group=" + group + ", calculation=" + id + ")");
    }

    // ---------------------------------------------------------------- 参数与编码

    static String baseUrl(CallContext ctx) {
        return ctx.setting("base-url")
                .filter(s -> !s.isBlank())
                .orElse("https://api.stripe.com")
                .replaceAll("/$", "");
    }

    /** {@code timeout}：ISO-8601（如 {@code PT1.5S}，与平台配置 shop.channel.tax.stripe.timeout 同写法）或毫秒数。 */
    static Duration timeout(CallContext ctx) {
        return ctx.setting("timeout")
                .filter(s -> !s.isBlank())
                .map(String::trim)
                .map(s -> s.chars().allMatch(Character::isDigit)
                        ? Duration.ofMillis(Long.parseLong(s))
                        : Duration.parse(s.toUpperCase(Locale.ROOT)))
                .orElse(DEFAULT_TIMEOUT);
    }

    static long longSetting(CallContext ctx, String key, long fallback) {
        return ctx.setting(key)
                .filter(s -> !s.isBlank())
                .map(s -> Long.parseLong(s.trim()))
                .orElse(fallback);
    }

    private static void address(Form form, String prefix, Address a) {
        form.addIfPresent(prefix + "[line1]", a.line1());
        form.addIfPresent(prefix + "[line2]", a.line2());
        form.addIfPresent(prefix + "[city]", a.city());
        form.addIfPresent(prefix + "[state]", a.state());
        form.addIfPresent(prefix + "[postal_code]", a.postalCode());
        form.addIfPresent(prefix + "[country]", a.country() == null ? "US" : a.country());
    }

    static long cents(Money m) {
        return m.amount().movePointRight(2).longValueExact();
    }

    static Money money(long cents) {
        return Money.usd(BigDecimal.valueOf(cents, 2));
    }

    /** 按顺序的表单参数（同名可重复），编码方式与 Spring 的 FormHttpMessageConverter 相同（URLEncoder，UTF-8）。 */
    static final class Form {
        private final List<Map.Entry<String, String>> params = new ArrayList<>();

        void add(String name, String value) {
            params.add(Map.entry(name, value));
        }

        void addIfPresent(String name, String value) {
            if (value != null && !value.isBlank()) {
                add(name, value);
            }
        }

        String encode() {
            return params.stream()
                    .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                            + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                    .collect(Collectors.joining("&"));
        }
    }
}
