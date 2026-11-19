package com.yuanyuan.spi.tck.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.analytics.AnalyticsCapability;
import com.yuanyuan.spi.analytics.AnalyticsEvent;
import com.yuanyuan.spi.analytics.AnalyticsLimits;
import com.yuanyuan.spi.analytics.AnalyticsSinkProvider;
import com.yuanyuan.spi.analytics.CaptureOutcome;
import com.yuanyuan.spi.analytics.FunnelQuery;
import com.yuanyuan.spi.analytics.FunnelQueryPort;
import com.yuanyuan.spi.analytics.FunnelResult;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.ai.AiModelProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 分析服务契约的 TCK（平台 SPI 计划 K2 步骤 8，platform-spi #431）。包的 {@code <Code>AnalyticsSinkProviderTckTest} 继承本类，交出一个按场景应答的
 * 「分析服务」（录制服务器 {@link TaxStubServer}，与税务、AI TCK 共用）：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）：FUNNEL_QUERY ↔ 漏斗端口；BATCH_CAPTURE 必须声明；IDENTIFY 不对应端口
 *   <li>一批事件一次请求发出，带全部事件 id；超过 {@link AnalyticsLimits#MAX_BATCH} 抛 INVALID_REQUEST 且不发请求
 *   <li>错误分类：429 → RATE_LIMITED（带 retry-after）；500 / 网络错误 / 读超时 → RETRYABLE；401 → AUTH_FAILED；明确拒收 → {@link
 *       CaptureOutcome.Rejected}（不抛）；异常消息与 toString 不含属性值与访客标识
 *   <li>漏斗端口按步骤顺序返回人数
 *   <li>凭证不齐时 health 为 DOWN，齐全时 UP，且 health 不访问外部服务
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class AnalyticsSinkProviderTck extends PackageTck {

    /** 分析契约的能力 → 端口。 */
    public static final ContractSpec<AnalyticsSinkProvider> SPEC = ContractSpec.of(AnalyticsSinkProvider.class)
            .port("funnels", AnalyticsSinkProvider::funnels, AnalyticsCapability.FUNNEL_QUERY.name())
            .capability(AnalyticsCapability.BATCH_CAPTURE.name(), AnalyticsCapability.IDENTIFY.name())
            .build();

    /** TCK 事件里带的访客标识与属性值：异常消息、toString 里不得出现。 */
    public static final String DISTINCT_MARKER = "tckdistinctmarker01";

    public static final String VALUE_MARKER = "tck-value-marker";

    /** 漏斗场景下「分析服务」应答的人数（按步骤顺序）。 */
    public static final List<Long> FUNNEL_COUNTS = List.of(40L, 12L, 5L);

    public static final List<String> FUNNEL_STEPS = List.of("session_started", "cart_item_added", "order_paid");

    /** 「分析服务」要模拟的场景。 */
    public enum Scenario {
        /** 正常受理采集；漏斗查询返回 {@link #FUNNEL_COUNTS}（与请求的步骤同序）。 */
        OK,
        /** 采集请求被明确拒收（PostHog：400 无效请求）。 */
        REJECTED,
        /** 401。 */
        AUTH_FAILED,
        /** 429，带 retry-after 头（秒）。 */
        RATE_LIMITED,
        /** 500。 */
        SERVER_ERROR
    }

    private TaxStubServer server;

    // ---------------------------------------------------------------- 包测试实现

    /** 指向录制服务器的连接参数；{@code timeout} 为包内单次请求的超时。 */
    protected abstract Map<String, String> settings(String baseUrl, Duration timeout);

    /** 齐全的凭证（测试值；含漏斗查询需要的凭证）。 */
    protected abstract Map<String, String> credentials();

    /** 按场景应答一个请求（采集与漏斗查询）。 */
    protected abstract Response respond(Request request, Scenario scenario);

    /** 这个采集请求里带的事件 id（提供方的线格式各不相同）。 */
    protected abstract List<String> capturedEventIds(Request request);

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final AnalyticsSinkProvider provider() {
        List<AnalyticsSinkProvider> found = packageUnderTest().providers().stream()
                .filter(AnalyticsSinkProvider.class::isInstance)
                .map(AnalyticsSinkProvider.class::cast)
                .toList();
        assertThat(found)
                .as("analytics sink providers registered in the package")
                .hasSize(1);
        return found.getFirst();
    }

    protected final TaxStubServer server() {
        if (server == null) {
            server = new TaxStubServer();
        }
        return server;
    }

    protected final CallContext ctx() {
        return ctx(credentials(), Duration.ofSeconds(5));
    }

    protected final CallContext ctx(Map<String, String> credentials, Duration timeout) {
        return AiModelProviderTck.callContext(credentials, settings(server().baseUrl(), timeout));
    }

    protected final void scenario(Scenario s) {
        server().clear();
        server().respondWith(r -> respond(r, s));
    }

    /** 一条带 TCK 标记的事件（访客标识与一个属性值是标记）。 */
    public static AnalyticsEvent event(String name) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("payment_method", VALUE_MARKER);
        props.put("amount", 12.5);
        props.put("logged_in", true);
        return new AnalyticsEvent(
                UUID.randomUUID().toString(), name, DISTINCT_MARKER, Instant.parse("2026-11-19T08:00:00Z"), props);
    }

    public static List<AnalyticsEvent> batch(int n) {
        List<AnalyticsEvent> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(event(i % 2 == 0 ? "cart_item_added" : "order_submitted"));
        }
        return out;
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
    public void descriptorDeclaresBatchCapture() {
        AnalyticsSinkProvider p = provider();
        assertThat(p.descriptor().code()).isNotBlank();
        assertThat(p.descriptor().contractMajor()).isEqualTo(1);
        assertThat(p.descriptor().declares(AnalyticsCapability.BATCH_CAPTURE.name()))
                .as("capture is mandatory")
                .isTrue();
    }

    @Test
    public void aBatchIsSentInOneRequestWithAllEventIds() {
        List<AnalyticsEvent> batch = batch(3);
        CaptureOutcome out = provider().capture(ctx(), batch);
        assertThat(out).isInstanceOf(CaptureOutcome.Accepted.class);
        assertThat(((CaptureOutcome.Accepted) out).count()).isEqualTo(3);
        assertThat(server().requests()).hasSize(1);
        assertThat(capturedEventIds(server().requests().getFirst()))
                .containsExactlyInAnyOrderElementsOf(
                        batch.stream().map(AnalyticsEvent::eventId).toList());
    }

    @Test
    public void emptyBatchSendsNothing() {
        CaptureOutcome out = provider().capture(ctx(), List.of());
        assertThat(out).isEqualTo(new CaptureOutcome.Accepted(0));
        assertThat(server().requests()).isEmpty();
    }

    @Test
    public void oversizedBatchIsRejectedWithoutCallingTheService() {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().capture(ctx(), batch(AnalyticsLimits.MAX_BATCH + 1)));
        assertThat(e).as("batch over the limit").isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(server().requests()).isEmpty();
    }

    @Test
    public void rejectedBatchIsAResultNotAnError() {
        scenario(Scenario.REJECTED);
        List<AnalyticsEvent> batch = batch(2);
        CaptureOutcome out = provider().capture(ctx(), batch);
        assertThat(out).isInstanceOf(CaptureOutcome.Rejected.class);
        assertThat(((CaptureOutcome.Rejected) out).eventIds())
                .containsExactlyInAnyOrderElementsOf(
                        batch.stream().map(AnalyticsEvent::eventId).toList());
        assertThat(out.toString()).doesNotContain(VALUE_MARKER).doesNotContain(DISTINCT_MARKER);
    }

    @Test
    public void errorsAreClassified() {
        SpiException limited = errorIn(Scenario.RATE_LIMITED);
        assertThat(limited.kind()).isEqualTo(SpiException.Kind.RATE_LIMITED);
        assertThat(limited.retryAfter()).as("retry-after is passed on").isPresent();
        assertThat(errorIn(Scenario.SERVER_ERROR).kind()).isEqualTo(SpiException.Kind.RETRYABLE);
        assertThat(errorIn(Scenario.AUTH_FAILED).kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);

        server().clear();
        server().respondWith(r -> Response.drop());
        assertThat(captureError(ctx()).kind()).as("network error").isEqualTo(SpiException.Kind.RETRYABLE);

        server().clear();
        server().respondWith(r -> respond(r, Scenario.OK).delayed(Duration.ofMillis(1500)));
        assertThat(captureError(ctx(credentials(), Duration.ofMillis(300))).kind())
                .as("read timeout: capture is deduplicated by event id, so resending is safe")
                .isEqualTo(SpiException.Kind.RETRYABLE);
    }

    @Test
    public void errorMessagesDoNotCarryEventContent() {
        for (Scenario s : List.of(Scenario.SERVER_ERROR, Scenario.AUTH_FAILED, Scenario.RATE_LIMITED)) {
            SpiException e = errorIn(s);
            assertThat(String.valueOf(e.getMessage()))
                    .as(s.name())
                    .doesNotContain(VALUE_MARKER)
                    .doesNotContain(DISTINCT_MARKER);
        }
    }

    @Test
    public void funnelPortReturnsCountsInStepOrder() {
        AnalyticsSinkProvider p = provider();
        Optional<FunnelQueryPort> port = p.funnels();
        if (!p.descriptor().declares(AnalyticsCapability.FUNNEL_QUERY.name())) {
            assertThat(port).isEmpty();
            return;
        }
        FunnelResult r = port.orElseThrow()
                .funnel(
                        ctx(),
                        new FunnelQuery(
                                FUNNEL_STEPS,
                                LocalDate.of(2026, 11, 1),
                                LocalDate.of(2026, 11, 19),
                                "America/Los_Angeles"));
        assertThat(r.steps()).extracting(FunnelResult.Step::event).containsExactlyElementsOf(FUNNEL_STEPS);
        assertThat(r.steps()).extracting(FunnelResult.Step::count).containsExactlyElementsOf(FUNNEL_COUNTS);
        assertThat(server().requests()).hasSize(1);
    }

    @Test
    public void funnelQueryErrorsAreClassified() {
        AnalyticsSinkProvider p = provider();
        if (!p.descriptor().declares(AnalyticsCapability.FUNNEL_QUERY.name())) {
            return;
        }
        FunnelQuery q = new FunnelQuery(FUNNEL_STEPS, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 19), null);
        scenario(Scenario.AUTH_FAILED);
        SpiException auth = catchThrowableOfType(
                SpiException.class, () -> p.funnels().orElseThrow().funnel(ctx(), q));
        assertThat(auth).isNotNull();
        assertThat(auth.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        scenario(Scenario.SERVER_ERROR);
        SpiException down = catchThrowableOfType(
                SpiException.class, () -> p.funnels().orElseThrow().funnel(ctx(), q));
        assertThat(down).isNotNull();
        assertThat(down.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }

    @Test
    public void healthFollowsCredentialsWithoutCallingTheService() {
        AnalyticsSinkProvider p = provider();
        assertThat(p.health(ctx()).state()).isEqualTo(HealthStatus.State.UP);
        assertThat(p.health(ctx(Map.of(), Duration.ofSeconds(2))).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(server().requests()).isEmpty();
    }

    // ---------------------------------------------------------------- 工具

    private SpiException errorIn(Scenario s) {
        scenario(s);
        return captureError(ctx());
    }

    private SpiException captureError(CallContext ctx) {
        SpiException e =
                catchThrowableOfType(SpiException.class, () -> provider().capture(ctx, batch(2)));
        assertThat(e).as("capture should throw SpiException").isNotNull();
        return e;
    }
}
