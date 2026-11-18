package com.yuanyuan.spi.tck.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.TokenCache;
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
import com.yuanyuan.spi.tax.TransactionPort;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 税务契约的 TCK（平台 SPI 计划 M4 步骤 1）。包的 {@code <Code>TaxEngineProviderTckTest} 继承本类，交出一个按场景应答的「税务引擎」：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）：CALCULATE ↔ 计算端口，COMMIT / REVERSE_FULL / REVERSE_PARTIAL ↔ 交易端口
 *   <li>一次计算只有一个发货地（契约模型只有一个 {@code shipFrom}；发出的请求里只出现一个发货地）；行税覆盖请求的每一行，金额与税额都是同一币种的 {@code Money}
 *   <li>写操作带平台给的幂等键，同样的输入重复调用发出同样的键、得到同一结果
 *   <li>错误分类：网络错误 → RETRYABLE；超时 → UNKNOWN_OUTCOME；429 → RATE_LIMITED；5xx → RETRYABLE；401 → AUTH_FAILED；
 *       返回行与请求行对不上 → INVALID_REQUEST（{@code inconsistent_response}）；地址无法定位 → BUSINESS_REJECTED（ADDRESS_INVALID）
 *   <li>凭证不齐时 health 为 DOWN，齐全时 UP，且 health 不访问外部系统
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class TaxEngineProviderTck extends PackageTck {

    /** 税务契约的能力 → 端口。 */
    public static final ContractSpec<TaxEngineProvider> SPEC = ContractSpec.of(TaxEngineProvider.class)
            .port("calculations", TaxEngineProvider::calculations, names(TaxCapability.CALCULATE))
            .port(
                    "transactions",
                    TaxEngineProvider::transactions,
                    names(TaxCapability.COMMIT, TaxCapability.REVERSE_FULL, TaxCapability.REVERSE_PARTIAL))
            .build();

    /** 「引擎」要模拟的场景。 */
    public enum Scenario {
        /** 正常应答（计算的行与 {@link #calculationRequest()} 的行键一致）。 */
        OK,
        /** 计算返回的行与请求对不上。 */
        INCONSISTENT,
        /** 收货地址无法定位税区。 */
        ADDRESS_INVALID,
        /** 401。 */
        AUTH_FAILED,
        /** 429。 */
        RATE_LIMITED,
        /** 500。 */
        SERVER_ERROR
    }

    /** 收货地址（TCK 固定）。 */
    public static final Address SHIP_TO = new Address("1 Main St", null, "Denver", "CO", "80202", "US");

    /** 发货地址（TCK 固定）。 */
    public static final Address SHIP_FROM = new Address("10 Dock Rd", null, "Ontario", "CA", "91761", "US");

    private TaxStubServer server;

    // ---------------------------------------------------------------- 包测试实现

    /** 指向录制服务器的连接参数（base-url 等）；{@code timeout} 为包内单次请求的超时。 */
    protected abstract Map<String, String> settings(String baseUrl, Duration timeout);

    /** 齐全的凭证（测试值）。 */
    protected abstract Map<String, String> credentials();

    /** 引擎的幂等请求头名（如 {@code Idempotency-Key}）。 */
    protected abstract String idempotencyHeader();

    /** 按场景应答一个请求。计算请求的行键见 {@link #calculationRequest()}；交易行引用用 {@code A}、{@code B}。 */
    protected abstract Response respond(Request request, Scenario scenario);

    /** 请求里能看出发货地的参数名前缀（如 Stripe 的 {@code ship_from_details}），用来断言只有一个发货地。 */
    protected abstract String shipFromMarker();

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final TaxEngineProvider provider() {
        List<TaxEngineProvider> found = packageUnderTest().providers().stream()
                .filter(TaxEngineProvider.class::isInstance)
                .map(TaxEngineProvider.class::cast)
                .toList();
        assertThat(found).as("tax engine providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    protected final TaxStubServer server() {
        if (server == null) {
            server = new TaxStubServer();
        }
        return server;
    }

    protected final CallContext ctx() {
        return ctx(credentials(), Duration.ofSeconds(2));
    }

    protected final CallContext ctx(Map<String, String> credentials, Duration timeout) {
        return callContext(credentials, settings(server().baseUrl(), timeout));
    }

    protected final void scenario(Scenario s) {
        server().clear();
        server().respondWith(r -> respond(r, s));
    }

    /** 两行（A 1 件 74.28、B 2 件 27.86）、运费 6.50、一个发货地。 */
    public static TaxCalculationRequest calculationRequest() {
        return new TaxCalculationRequest(
                "1-CA",
                "USD",
                SHIP_TO,
                SHIP_FROM,
                List.of(
                        new TaxCalculationLine("A", Quantity.of(1), Money.usd("74.28"), "txcd_99999999"),
                        new TaxCalculationLine("B", Quantity.of(2), Money.usd("27.86"), "txcd_99999999")),
                Money.usd("6.50"));
    }

    @BeforeEach
    void resetServer() {
        scenario(Scenario.OK);
    }

    @AfterAll
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    public void descriptorIsTaxEngineProvider() {
        CapabilityProvider p = provider();
        assertThat(p).isInstanceOf(TaxEngineProvider.class);
        assertThat(p.descriptor().capabilities()).contains(TaxCapability.CALCULATE.name());
    }

    @Test
    public void calculationHasOneShipFromAndMoneyInOneCurrency() {
        TaxCalculation c = provider().calculations().calculate(ctx(), calculationRequest());
        assertThat(c.calculationId()).isNotBlank();
        assertThat(c.lineTax().keySet()).containsExactlyInAnyOrder("A", "B");
        assertThat(Stream.concat(c.lineTax().values().stream(), Stream.of(c.shippingTax()))
                        .map(Money::currency)
                        .distinct())
                .containsExactly(Money.usd("0").currency());
        List<Request> sent = server().requests();
        assertThat(sent).as("one calculation request").isNotEmpty();
        String body = sent.getFirst().body() + " " + sent.getFirst().path();
        long shipFroms = java.util.Arrays.stream(
                        java.net.URLDecoder.decode(body, java.nio.charset.StandardCharsets.UTF_8)
                                .split("[&?]"))
                .filter(kv -> kv.startsWith(shipFromMarker()) && kv.contains("[postal_code]"))
                .count();
        assertThat(shipFroms).as("exactly one ship-from per calculation").isEqualTo(1);
    }

    @Test
    public void writesCarryThePlatformIdempotencyKeyAndRepeatsAreStable() {
        TaxEngineProvider p = provider();
        if (!p.descriptor().declares(TaxCapability.COMMIT.name())) {
            return;
        }
        TransactionPort tx = p.transactions().orElseThrow();
        TaxTransaction first = tx.createFromCalculation(ctx(), "taxcalc_tck", "S-TCK", "commit-taxcalc_tck");
        List<String> keys = keysSent();
        server().clear();
        TaxTransaction again = tx.createFromCalculation(ctx(), "taxcalc_tck", "S-TCK", "commit-taxcalc_tck");
        assertThat(keys).containsOnly("commit-taxcalc_tck");
        assertThat(keysSent()).isEqualTo(keys);
        assertThat(again).isEqualTo(first);
        assertThat(first.lines()).allSatisfy(l -> assertThat(l.providerLineId()).isNotBlank());

        server().clear();
        TaxReversalRequest partial = new TaxReversalRequest(
                first.transactionId(),
                "R-TCK",
                "reverse-R-TCK",
                false,
                List.of(new TaxReversalLine(
                        first.lines().getFirst().providerLineId(),
                        first.lines().getFirst().lineRef(),
                        Money.usd("1.00"),
                        Money.usd("0.10"))),
                null,
                null);
        TaxReversal r1 = tx.reverse(ctx(), partial);
        TaxReversal r2 = tx.reverse(ctx(), partial);
        assertThat(keysSent()).containsOnly("reverse-R-TCK");
        assertThat(r2).isEqualTo(r1);
    }

    @Test
    public void errorsAreClassified() {
        assertThat(kindOf(Scenario.RATE_LIMITED)).isEqualTo(SpiException.Kind.RATE_LIMITED);
        assertThat(kindOf(Scenario.SERVER_ERROR)).isEqualTo(SpiException.Kind.RETRYABLE);
        assertThat(kindOf(Scenario.AUTH_FAILED)).isEqualTo(SpiException.Kind.AUTH_FAILED);

        server().clear();
        server().respondWith(r -> Response.drop());
        assertThat(calculateError(ctx()).kind()).as("network error").isEqualTo(SpiException.Kind.RETRYABLE);

        server().clear();
        server().respondWith(r -> respond(r, Scenario.OK).delayed(Duration.ofMillis(1200)));
        assertThat(calculateError(ctx(credentials(), Duration.ofMillis(300))).kind())
                .as("timeout")
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    public void inconsistentResponseIsAnInvalidRequestThatIsNotAnOutage() {
        scenario(Scenario.INCONSISTENT);
        SpiException e = calculateError(ctx());
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(TaxReasons.INCONSISTENT_RESPONSE);
    }

    @Test
    public void unlocatableAddressIsRejected() {
        scenario(Scenario.ADDRESS_INVALID);
        SpiException e = calculateError(ctx());
        assertThat(e.kind()).isEqualTo(SpiException.Kind.BUSINESS_REJECTED);
        assertThat(e.reasonCode()).contains(TaxReasons.ADDRESS_INVALID);
    }

    @Test
    public void healthFollowsCredentialsWithoutCallingTheEngine() {
        TaxEngineProvider p = provider();
        assertThat(p.health(ctx()).state()).isEqualTo(HealthStatus.State.UP);
        assertThat(p.health(ctx(Map.of(), Duration.ofSeconds(2))).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(server().requests()).isEmpty();
    }

    // ---------------------------------------------------------------- 工具

    private SpiException.Kind kindOf(Scenario s) {
        scenario(s);
        return calculateError(ctx()).kind();
    }

    private SpiException calculateError(CallContext ctx) {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().calculations().calculate(ctx, calculationRequest()));
        assertThat(e).as("calculate should throw SpiException").isNotNull();
        return e;
    }

    private List<String> keysSent() {
        return server().requests().stream()
                .map(r -> r.header(idempotencyHeader()))
                .filter(k -> k != null && !k.isBlank())
                .toList();
    }

    private static String[] names(TaxCapability... caps) {
        return Stream.of(caps).map(Enum::name).toArray(String[]::new);
    }

    /** 连接 {@code tck}（沙箱）、给定凭证与参数、进程内令牌缓存。 */
    public static CallContext callContext(Map<String, String> credentials, Map<String, String> settings) {
        Clock clock = Clock.systemUTC();
        Map<String, String> creds = Map.copyOf(credentials);
        return new CallContext(
                BizContext.of("vsmall.2c"),
                new ConnectionRef("tck", "", ConnectionRef.Environment.SANDBOX),
                name -> Optional.ofNullable(creds.get(name)).filter(v -> !v.isBlank()),
                new MapTokenCache(),
                CallBudget.unlimited(),
                settings,
                Deadline.after(clock, Duration.ofMinutes(1)),
                clock);
    }

    private static final class MapTokenCache implements TokenCache {
        private final Map<String, Token> tokens = new ConcurrentHashMap<>();

        @Override
        public String get(String key, Supplier<Token> loader) {
            Token t = tokens.get(key);
            if (t == null || t.isExpired(java.time.Instant.now())) {
                t = loader.get();
                tokens.put(key, t);
            }
            return t.value();
        }

        @Override
        public void invalidate(String key) {
            tokens.remove(key);
        }
    }
}
