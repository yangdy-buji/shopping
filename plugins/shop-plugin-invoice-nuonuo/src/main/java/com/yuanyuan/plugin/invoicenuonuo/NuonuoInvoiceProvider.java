package com.yuanyuan.plugin.invoicenuonuo;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.TokenCache;
import com.yuanyuan.spi.invoice.InvoiceCapability;
import com.yuanyuan.spi.invoice.InvoiceIssueRequest;
import com.yuanyuan.spi.invoice.InvoiceKind;
import com.yuanyuan.spi.invoice.InvoiceLine;
import com.yuanyuan.spi.invoice.InvoicePort;
import com.yuanyuan.spi.invoice.InvoiceProvider;
import com.yuanyuan.spi.invoice.InvoiceResult;
import com.yuanyuan.spi.invoice.InvoiceStatus;
import com.yuanyuan.spi.invoice.InvoiceSubmission;
import com.yuanyuan.spi.invoice.InvoiceTitle;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 诺诺电子发票接入包（中国站 C3-4b，cn-#38；诺诺开放平台“自用型应用”）。
 *
 * <ul>
 *   <li>开蓝票 {@code nuonuo.OpeMplatform.requestBillingNew}：订单号 = 平台开票请求号（幂等键），数电普票 {@code pc} / 专票 {@code bs}，含税
 *       （{@code withTaxFlag=1}），行税额与不含税金额用平台拆好的数，单价 = 金额 ÷ 数量；返回流水号只表示受理。报 E9106（订单号重复）时按订单号查询，
 *       查到即按受理返回同一流水号
 *   <li>查询 {@code nuonuo.OpeMplatform.queryInvoiceResult}（按订单号）：状态 2 已开具，20 / 21 开具中，22 / 24 失败，3 / 31 作废；查无为空
 *   <li>红冲与开票结果推送不声明（数电红字确认单与推送验签的官方字段未确认，cn-#38）：平台在没有红冲端口时转人工
 * </ul>
 *
 * 连接：凭证 {@code appKey}、{@code appSecret}；参数 {@code seller-tax-no}（销方税号，也是请求头 userTax）、{@code clerk}（开票员）、
 * {@code base-url}（网关，缺省生产 {@value #GATEWAY}；沙箱 https://sandbox.nuonuocs.cn/open/v1/services）、{@code token-url}（缺省 {@value #TOKEN_URL}）、
 * {@code push-mode}（-1 不推送 / 0 邮箱 / 1 手机 / 2 都推；缺省按抬头里有的联系方式）、{@code callback-url}（可空）、
 * {@code connect-timeout-ms} / {@code read-timeout-ms}（3000 / 10000）。
 *
 * <p>accessToken 经平台令牌缓存（键 {@code access-token}）保管，有效 24 小时，提前 10 分钟重取；诺诺限每个应用 30 天最多换 50 次，进程重启会重取，
 * 换取时记一条 INFO 日志便于核对次数。日志与异常不记报文（含购方信息）。
 */
public class NuonuoInvoiceProvider implements InvoiceProvider {

    public static final String CODE = "nuonuo";

    static final String GATEWAY = "https://sdk.nuonuo.com/open/v1/services";
    static final String TOKEN_URL = "https://open.nuonuo.com/accessToken";
    static final String TOKEN_KEY = "access-token";
    static final String ISSUE = "nuonuo.OpeMplatform.requestBillingNew";
    static final String QUERY = "nuonuo.OpeMplatform.queryInvoiceResult";

    static final Set<String> CAPABILITIES =
            Set.of(InvoiceCapability.ISSUE.name(), InvoiceCapability.QUERY.name(), InvoiceCapability.SPECIAL.name());

    static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Currency CNY = Currency.getInstance("CNY");
    private static final Logger log = LoggerFactory.getLogger(NuonuoInvoiceProvider.class);

    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();
    private final Invoices invoices = new Invoices();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "诺诺电子发票", "1.0", CAPABILITIES);
    }

    /** 凭证与销方税号、开票员齐全才 UP（不访问诺诺）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        boolean ok = present(ctx.credentials().get("appKey"))
                && present(ctx.credentials().get("appSecret"))
                && present(ctx.setting("seller-tax-no"))
                && present(ctx.setting("clerk"));
        return ok
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down(
                        "appKey, appSecret, seller-tax-no or clerk missing",
                        ctx.clock().instant());
    }

    @Override
    public InvoicePort invoices() {
        return invoices;
    }

    // ---------------------------------------------------------------- 开票与查询

    final class Invoices implements InvoicePort {

        @Override
        public InvoiceSubmission issue(CallContext ctx, InvoiceIssueRequest request) {
            JsonNode res = call(ctx, ISSUE, issueBody(ctx, request), true);
            String code = text(res, "code");
            if ("E0000".equals(code)) {
                return new InvoiceSubmission.Accepted(
                        request.requestNo(), text(res.path("result"), "invoiceSerialNum"));
            }
            if ("E9106".equals(code)) {
                // 订单号重复：同一请求号已受理过，按订单号查回原流水号
                return query(ctx, request.requestNo())
                        .<InvoiceSubmission>map(
                                r -> new InvoiceSubmission.Accepted(r.requestNo(), r.providerSerialNo()))
                        .orElseThrow(() -> SpiException.unknownOutcome(
                                "nuonuo issue E9106 but the order number is not found", null));
            }
            throwIfChannelError(ctx, ISSUE, code);
            String describe = NuonuoCodec.scrub(text(res, "describe"), request.buyer());
            log.warn("nuonuo issue rejected: code={}", code);
            return new InvoiceSubmission.Rejected(
                    request.requestNo(),
                    NuonuoCodec.reasonOf(describe),
                    code + " " + (describe == null ? "" : describe));
        }

        @Override
        public Optional<InvoiceResult> query(CallContext ctx, String requestNo) {
            ObjectNode body = JSON.createObjectNode();
            body.putArray("serialNos");
            body.putArray("orderNos").add(requestNo);
            body.put("isOfferInvoiceDetail", "0");
            JsonNode res = call(ctx, QUERY, body, false);
            String code = text(res, "code");
            if (!"E0000".equals(code)) {
                throwIfChannelError(ctx, QUERY, code);
                String describe = text(res, "describe");
                if (describe != null && (describe.contains("不存在") || describe.contains("未找到"))) {
                    return Optional.empty();
                }
                throw SpiException.invalidRequest("nuonuo query " + code);
            }
            JsonNode result = res.path("result");
            if (!result.isArray()) {
                return Optional.empty();
            }
            for (JsonNode item : result) {
                String orderNo = text(item, "orderNo");
                if (orderNo == null || orderNo.equals(requestNo)) {
                    return Optional.of(result(requestNo, item));
                }
            }
            return Optional.empty();
        }
    }

    static InvoiceResult result(String requestNo, JsonNode item) {
        String serial = text(item, "serialNo");
        String status = text(item, "status");
        String invoiceNo =
                Optional.ofNullable(text(item, "allElectronicInvoiceNumber")).orElse(text(item, "invoiceNo"));
        InvoiceStatus s = switch (status == null ? "" : status) {
            case "2" -> InvoiceStatus.ISSUED;
            case "22", "24" -> InvoiceStatus.FAILED;
            case "3", "31" -> InvoiceStatus.VOIDED;
            default -> InvoiceStatus.PROCESSING;
        };
        if (s == InvoiceStatus.ISSUED && (invoiceNo == null || invoiceNo.isBlank())) {
            s = InvoiceStatus.PROCESSING;
        }
        if (s == InvoiceStatus.PROCESSING) {
            return InvoiceResult.processing(requestNo, serial);
        }
        return new InvoiceResult(
                requestNo,
                serial,
                s,
                invoiceNo,
                NuonuoCodec.parseTime(text(item, "invoiceTime")),
                amount(Optional.ofNullable(text(item, "orderAmount")).orElse(text(item, "taxIncludedAmount"))),
                amount(Optional.ofNullable(text(item, "taxAmount")).orElse(text(item, "tax"))),
                text(item, "pdfUrl"),
                text(item, "ofdUrl"),
                s == InvoiceStatus.FAILED
                        ? Optional.ofNullable(text(item, "failCause")).orElse(text(item, "statusMsg"))
                        : null);
    }

    static ObjectNode issueBody(CallContext ctx, InvoiceIssueRequest r) {
        InvoiceTitle b = r.buyer();
        ObjectNode order = JSON.createObjectNode();
        order.put("buyerName", b.name());
        putIf(order, "buyerTaxNum", b.taxNo());
        putIf(order, "buyerTel", b.phone());
        putIf(order, "buyerAddress", b.address());
        if (b.bankName() != null || b.bankAccount() != null) {
            order.put("buyerAccount", (nz(b.bankName()) + " " + nz(b.bankAccount())).trim());
        }
        putIf(order, "buyerPhone", b.mobile());
        putIf(order, "email", b.email());
        order.put("salerTaxNum", ctx.setting("seller-tax-no").orElse(""));
        order.put("clerk", ctx.setting("clerk").orElse(""));
        order.put("orderNo", r.requestNo());
        order.put("invoiceDate", NuonuoCodec.dateTime(r.requestedAt()));
        order.put("invoiceType", "1");
        order.put("invoiceLine", r.kind() == InvoiceKind.DIGITAL_SPECIAL ? "bs" : "pc");
        order.put(
                "pushMode",
                ctx.setting("push-mode").filter(s -> s.matches("-1|0|1|2")).orElse(pushMode(b)));
        ctx.setting("callback-url").filter(s -> !s.isBlank()).ifPresent(u -> order.put("callBackUrl", u));
        order.put("naturalPersonFlag", b.type() == InvoiceTitle.Type.PERSONAL ? "1" : "0");
        if (r.remark() != null && !r.remark().isBlank()) {
            order.put("remark", r.remark().length() > 200 ? r.remark().substring(0, 200) : r.remark());
        }
        ArrayNode details = order.putArray("invoiceDetail");
        for (InvoiceLine l : r.lines()) {
            ObjectNode d = details.addObject();
            d.put("goodsName", l.name());
            d.put("goodsCode", l.taxCode());
            putIf(d, "specType", l.spec());
            putIf(d, "unit", l.unit());
            d.put("withTaxFlag", "1");
            d.put("price", NuonuoCodec.unitPrice(l.amount().amount(), l.quantity()));
            d.put("num", NuonuoCodec.plain(l.quantity()));
            d.put("taxRate", NuonuoCodec.plain(l.taxRate()));
            d.put("tax", NuonuoCodec.money(l.taxAmount().amount()));
            d.put("taxExcludedAmount", NuonuoCodec.money(l.amountExcludingTax().amount()));
            d.put("taxIncludedAmount", NuonuoCodec.money(l.amount().amount()));
            d.put("invoiceLineProperty", "0");
        }
        ObjectNode body = JSON.createObjectNode();
        body.set("order", order);
        return body;
    }

    private static String pushMode(InvoiceTitle b) {
        boolean mobile = present(Optional.ofNullable(b.mobile()));
        boolean email = present(Optional.ofNullable(b.email()));
        return mobile && email ? "2" : mobile ? "1" : email ? "0" : "-1";
    }

    // ---------------------------------------------------------------- 调用

    /** 网关层的错误码：鉴权（清令牌）、限流、繁忙；其余由调用方按业务处理。 */
    private void throwIfChannelError(CallContext ctx, String method, String code) {
        if (code == null) {
            throw SpiException.retryable("nuonuo " + method + " returned no code");
        }
        if (code.startsWith("0703") || code.startsWith("0704")) {
            ctx.tokens().invalidate(TOKEN_KEY);
            throw SpiException.authFailed("nuonuo " + method + " " + code);
        }
        if (code.equals("070201") || code.equals("070204")) {
            throw SpiException.rateLimited("nuonuo " + method + " " + code, null);
        }
        if (code.equals("040102") || code.equals("0203")) {
            throw SpiException.retryable("nuonuo " + method + " " + code);
        }
    }

    JsonNode call(CallContext ctx, String method, ObjectNode body, boolean write) {
        ctx.checkDeadline();
        String appKey = credential(ctx, "appKey");
        String appSecret = credential(ctx, "appSecret");
        String token = ctx.tokens().get(TOKEN_KEY, () -> fetchToken(ctx, appKey, appSecret));
        String json = JSON.writeValueAsString(body);
        String senid = UUID.randomUUID().toString().replace("-", "");
        String nonce = String.valueOf(ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000));
        long ts = ctx.clock().instant().getEpochSecond();
        String url = ctx.setting("base-url").filter(s -> !s.isBlank()).orElse(GATEWAY) + "?senid=" + senid + "&nonce="
                + nonce + "&timestamp=" + ts + "&appkey=" + enc(appKey);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(longSetting(ctx, "read-timeout-ms", 10000)))
                .header("Content-Type", "application/json;charset=utf-8")
                .header("X-Nuonuo-Sign", NuonuoCodec.sign(appSecret, appKey, senid, nonce, ts, json))
                .header("accessToken", token)
                .header("userTax", ctx.setting("seller-tax-no").orElse(""))
                .header("method", method)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res = send(ctx, req, method, write);
        int s = res.statusCode();
        if (s == 401 || s == 403) {
            ctx.tokens().invalidate(TOKEN_KEY);
            throw SpiException.authFailed("nuonuo " + method + " http " + s);
        }
        if (s == 429) {
            throw SpiException.rateLimited("nuonuo " + method + " 429", null);
        }
        if (s / 100 != 2) {
            log.warn("nuonuo {} http status {}", method, s);
            // 开票按订单号幂等，5xx 后重提不会重复开具
            throw SpiException.retryable("nuonuo " + method + " http " + s);
        }
        return object(res.body(), method);
    }

    private TokenCache.Token fetchToken(CallContext ctx, String appKey, String appSecret) {
        String url = ctx.setting("token-url").filter(s -> !s.isBlank()).orElse(TOKEN_URL);
        String form =
                "client_id=" + enc(appKey) + "&client_secret=" + enc(appSecret) + "&grant_type=client_credentials";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(longSetting(ctx, "read-timeout-ms", 10000)))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res = send(ctx, req, "accessToken", false);
        int s = res.statusCode();
        if (s >= 500) {
            throw SpiException.retryable("nuonuo accessToken http " + s);
        }
        JsonNode n = s / 100 == 2 ? object(res.body(), "accessToken") : JSON.createObjectNode();
        String token = text(n, "access_token");
        if (token == null || token.isBlank()) {
            throw SpiException.authFailed("nuonuo accessToken rejected "
                    + Optional.ofNullable(text(n, "error")).orElse("http " + s));
        }
        long ttl = Optional.ofNullable(text(n, "expires_in"))
                .filter(v -> v.matches("\\d{1,9}"))
                .map(Long::parseLong)
                .orElse(86_400L);
        log.info("nuonuo access token fetched (nuonuo allows 50 token requests per app every 30 days)");
        return new TokenCache.Token(token, ctx.clock().instant().plusSeconds(Math.max(60, ttl - 600)));
    }

    private HttpResponse<String> send(CallContext ctx, HttpRequest req, String method, boolean write) {
        try {
            return http(ctx).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpConnectTimeoutException | ConnectException e) {
            throw SpiException.notSent("nuonuo " + method + " connect failed", e);
        } catch (HttpTimeoutException e) {
            throw write
                    ? SpiException.unknownOutcome("nuonuo " + method + " timeout", e)
                    : SpiException.retryable("nuonuo " + method + " timeout", e);
        } catch (IOException e) {
            // 开票按订单号幂等：连接中断后重提不会重复开具
            throw SpiException.retryable("nuonuo " + method + " io error", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.retryable("nuonuo " + method + " interrupted", e);
        }
    }

    private static JsonNode object(String body, String method) {
        try {
            JsonNode n = JSON.readTree(body);
            if (n == null || !n.isObject()) {
                throw SpiException.retryable("nuonuo " + method + " returned non-object");
            }
            return n;
        } catch (JacksonException e) {
            throw SpiException.retryable("nuonuo " + method + " returned non-json");
        }
    }

    private HttpClient http(CallContext ctx) {
        long connect = longSetting(ctx, "connect-timeout-ms", 3000);
        return clients.computeIfAbsent(
                connect,
                ms -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(ms))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    // ---------------------------------------------------------------- 工具

    private static String credential(CallContext ctx, String name) {
        return ctx.credentials()
                .get(name)
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("nuonuo " + name + " missing"));
    }

    private static long longSetting(CallContext ctx, String key, long dflt) {
        return ctx.setting(key)
                .filter(s -> s.matches("\\d{1,7}"))
                .map(Long::parseLong)
                .orElse(dflt);
    }

    static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static Money amount(String raw) {
        if (raw == null || !raw.trim().matches("-?\\d+(\\.\\d+)?")) {
            return null;
        }
        return Money.of(new BigDecimal(raw.trim()).setScale(2, RoundingMode.HALF_UP), CNY);
    }

    private static void putIf(ObjectNode n, String field, String value) {
        if (value != null && !value.isBlank()) {
            n.put(field, value);
        }
    }

    private static boolean present(Optional<String> v) {
        return v.filter(s -> !s.isBlank()).isPresent();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
