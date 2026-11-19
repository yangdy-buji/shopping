package com.yuanyuan.spi.tck.trend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.DiscoverQuery;
import com.yuanyuan.spi.trend.Evidence;
import com.yuanyuan.spi.trend.InboundPayload;
import com.yuanyuan.spi.trend.Page;
import com.yuanyuan.spi.trend.TextGuards;
import com.yuanyuan.spi.trend.TimeSeries;
import com.yuanyuan.spi.trend.TrendProfileValidator;
import com.yuanyuan.spi.trend.TrendReasons;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProfile;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import com.yuanyuan.spi.trend.VerifyQuery;
import com.yuanyuan.spi.trend.Window;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * 热度来源契约的行为用例（选品页「注册与契约测试」，平台 SPI 计划 X1 步骤 2）。写成接口里的 {@code default @Test} 方法，两种实现方共用：
 *
 * <ul>
 *   <li>接入包：{@link TrendSourceProviderTck}（另带 {@code PackageTck} 的产物检查）；
 *   <li>平台默认提供方（selection 模块的站内、人工、网页搜索来源，没有包产物）：测试类直接实现本接口。
 * </ul>
 *
 * 用例：声明自洽、dedupKey 稳定、分页在声明的上限内结束、每次外部调用前都申请预算（额度不足不发请求）、metricType 与地区在声明范围内、证据链接是 https、
 * 不含个人信息、导入解析幂等、验证关键词上限、429 / 5xx / 401 的分类、health 不访问外部。实现方用 {@link #simulate} 交出外部服务的场景；
 * 做不到的场景返回 false（对应用例跳过）。
 */
public interface TrendSourceBehaviorTck {

    /** 外部服务要模拟的场景。 */
    enum Scenario {
        /** 正常应答（含至少两页的发现结果时更好）。 */
        OK,
        /** 429，带 retry-after。 */
        RATE_LIMITED,
        /** 5xx。 */
        SERVER_ERROR,
        /** 401 / 403。 */
        AUTH_FAILED
    }

    Instant NOW = Instant.parse("2026-11-19T11:00:00Z");
    Window WEEK = Window.ending(NOW, Duration.ofDays(7));

    // ---------------------------------------------------------------- 实现方交出

    /** 被测提供方。 */
    TrendSourceProvider trendProvider();

    /** 指向模拟外部服务的上下文，预算用给定的替身。 */
    CallContext trendContext(CallBudget budget);

    /** 切换外部服务场景；做不到返回 false（用例跳过）。没有外部服务的来源对 OK 返回 true、其余返回 false。 */
    boolean simulate(Scenario scenario);

    /** 到目前为止外部服务收到的请求数（没有外部服务的来源恒为 0）。 */
    default long externalRequests() {
        return 0;
    }

    /** 验证用的关键词。 */
    default List<String> sampleKeywords() {
        return List.of("neck fan", "heated vest");
    }

    /** 导入样例（有导入端口时必须给）。 */
    default Optional<InboundPayload> samplePayload() {
        return Optional.empty();
    }

    // ---------------------------------------------------------------- 用例

    @Test
    default void profileIsConsistentWithPorts() {
        assertThat(TrendProfileValidator.violations(trendProvider()))
                .as("trend profile")
                .isEmpty();
    }

    @Test
    default void pulledSignalsHaveStableKeysAndDeclaredMetrics() {
        assumeTrue(simulate(Scenario.OK));
        List<TrendSignal> first = pullAll(CountingBudget.allowing());
        assumeTrue(simulate(Scenario.OK));
        List<TrendSignal> second = pullAll(CountingBudget.allowing());
        assertThat(second.stream().map(TrendSignal::dedupKey).toList())
                .as("dedupKey stable across identical runs")
                .containsExactlyElementsOf(
                        first.stream().map(TrendSignal::dedupKey).toList());
        assertThat(first.stream().map(TrendSignal::dedupKey).distinct().count())
                .as("dedupKey unique within one run")
                .isEqualTo(first.size());
        TrendSourceProfile p = trendProvider().profile();
        for (TrendSignal s : first) {
            assertThat(p.metricTypes()).as("metricType of " + s.dedupKey()).contains(s.metricType());
            assertThat(p.signalKinds()).as("kind of " + s.dedupKey()).contains(s.kind());
            assertThat(p.regions()).as("region of " + s.dedupKey()).contains(s.region());
        }
    }

    @Test
    default void discoverPaginationEndsWithinTheDeclaredLimit() {
        assumeTrue(trendProvider().discover().isPresent());
        assumeTrue(simulate(Scenario.OK));
        int max = trendProvider().profile().quota().maxDiscoverPages();
        Optional<String> cursor = Optional.empty();
        int pages = 0;
        do {
            Page<TrendSignal> page = trendProvider()
                    .discover()
                    .orElseThrow()
                    .discover(trendContext(CountingBudget.allowing()), new DiscoverQuery("US", WEEK, 50), cursor);
            cursor = page.nextCursor();
            pages++;
        } while (cursor.isPresent() && pages <= max);
        assertThat(pages).as("pages until the cursor is empty").isLessThanOrEqualTo(max);
    }

    @Test
    default void budgetIsAcquiredBeforeEveryExternalCall() {
        assumeTrue(simulate(Scenario.OK));
        long before = externalRequests();
        CountingBudget budget = CountingBudget.allowing();
        pullAll(budget);
        long sent = externalRequests() - before;
        assertThat((long) budget.acquires().size())
                .as("budget acquisitions vs external requests")
                .isGreaterThanOrEqualTo(sent);
        assertThat(budget.acquires()).allSatisfy(a -> assertThat(a.units()).isNotNegative());
    }

    @Test
    default void exhaustedBudgetSendsNothing() {
        assumeTrue(simulate(Scenario.OK));
        long before = externalRequests();
        CountingBudget budget = CountingBudget.refusing();
        for (Runnable call : pullCalls(budget)) {
            try {
                call.run();
            } catch (SpiException e) {
                assertThat(e.kind()).as("refused budget").isEqualTo(SpiException.Kind.QUOTA_EXHAUSTED);
            }
        }
        assertThat(externalRequests() - before)
                .as("requests sent with a refused budget")
                .isZero();
    }

    @Test
    default void signalsCarryHttpsEvidenceAndNoPersonalData() {
        assumeTrue(simulate(Scenario.OK));
        List<TrendSignal> all = new ArrayList<>(pullAll(CountingBudget.allowing()));
        samplePayload().ifPresent(payload -> all.addAll(parse(payload)));
        for (TrendSignal s : all) {
            assertThat(TextGuards.looksLikePii(s.subject()))
                    .as("subject " + s.dedupKey())
                    .isFalse();
            for (Evidence e : s.evidence()) {
                URI uri = URI.create(e.url());
                assertThat(uri.getScheme()).isEqualToIgnoringCase("https");
                assertThat(uri.getHost()).isNotBlank();
                assertThat(TextGuards.looksLikePii(e.excerpt()))
                        .as("excerpt " + s.dedupKey())
                        .isFalse();
                assertThat(TextGuards.looksLikePii(e.title()))
                        .as("title " + s.dedupKey())
                        .isFalse();
            }
        }
    }

    @Test
    default void inboundParseIsIdempotent() {
        assumeTrue(trendProvider().inbound().isPresent());
        InboundPayload payload =
                samplePayload().orElseThrow(() -> new AssertionError("inbound sources must give samplePayload()"));
        List<TrendSignal> a = parse(payload);
        List<TrendSignal> b = parse(payload);
        assertThat(a).isNotEmpty();
        assertThat(b.stream().map(TrendSignal::dedupKey).toList())
                .containsExactlyElementsOf(a.stream().map(TrendSignal::dedupKey).toList());
    }

    @Test
    default void verifyRejectsTooManyKeywords() {
        assumeTrue(trendProvider().verify().isPresent());
        int max = trendProvider().profile().quota().maxKeywordsPerVerify();
        List<String> many =
                IntStream.rangeClosed(0, max).mapToObj(i -> "kw" + i).toList();
        long before = externalRequests();
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> trendProvider()
                        .verify()
                        .orElseThrow()
                        .verify(trendContext(CountingBudget.allowing()), new VerifyQuery(many, "US", WEEK)));
        assertThat(e).as("verify with " + many.size() + " keywords").isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(TrendReasons.TOO_MANY_KEYWORDS);
        assertThat(externalRequests() - before).isZero();
    }

    @Test
    default void rateLimitIsClassified() {
        classified(Scenario.RATE_LIMITED, SpiException.Kind.RATE_LIMITED);
    }

    @Test
    default void serverErrorIsRetryable() {
        classified(Scenario.SERVER_ERROR, SpiException.Kind.RETRYABLE);
    }

    @Test
    default void authFailureIsClassified() {
        classified(Scenario.AUTH_FAILED, SpiException.Kind.AUTH_FAILED);
    }

    @Test
    default void healthDoesNotCallOut() {
        assumeTrue(simulate(Scenario.OK));
        long before = externalRequests();
        assertThat(trendProvider().health(trendContext(CallBudget.unlimited()))).isNotNull();
        assertThat(externalRequests() - before).isZero();
    }

    // ---------------------------------------------------------------- 辅助

    private void classified(Scenario scenario, SpiException.Kind expected) {
        assumeTrue(simulate(scenario));
        List<Runnable> calls = pullCalls(CountingBudget.allowing());
        assumeTrue(!calls.isEmpty());
        SpiException e = catchThrowableOfType(SpiException.class, calls.getFirst()::run);
        assertThat(e).as(scenario + " must raise SpiException").isNotNull();
        assertThat(e.kind()).as(scenario.name()).isEqualTo(expected);
        assertThat(String.valueOf(e.getMessage()))
                .as("message must not leak credentials")
                .doesNotContain("tck-secret");
    }

    private List<TrendSignal> parse(InboundPayload payload) {
        return trendProvider().inbound().orElseThrow().parse(trendContext(CountingBudget.allowing()), payload);
    }

    /** 每个拉取端口各一次调用（发现取第一页）。 */
    private List<Runnable> pullCalls(CountingBudget budget) {
        List<Runnable> calls = new ArrayList<>();
        TrendSourceProvider p = trendProvider();
        p.discover()
                .ifPresent(d -> calls.add(
                        () -> d.discover(trendContext(budget), new DiscoverQuery("US", WEEK, 50), Optional.empty())));
        p.verify()
                .ifPresent(v -> calls.add(() -> v.verify(
                        trendContext(budget), new VerifyQuery(sampleKeywords().subList(0, 1), "US", WEEK))));
        p.series()
                .ifPresent(s -> calls.add(
                        () -> s.series(trendContext(budget), sampleKeywords().getFirst(), "US", WEEK)));
        return calls;
    }

    /** 发现翻完全部页（不超过声明上限）、验证全部样例关键词、取一次序列；返回发现与验证的信号（按出现顺序）。 */
    private List<TrendSignal> pullAll(CountingBudget budget) {
        List<TrendSignal> out = new ArrayList<>();
        TrendSourceProvider p = trendProvider();
        int maxPages = p.profile().quota().maxDiscoverPages();
        p.discover().ifPresent(d -> {
            Optional<String> cursor = Optional.empty();
            int pages = 0;
            do {
                Page<TrendSignal> page = d.discover(trendContext(budget), new DiscoverQuery("US", WEEK, 50), cursor);
                out.addAll(page.items());
                cursor = page.nextCursor();
                pages++;
            } while (cursor.isPresent() && pages < maxPages);
        });
        p.verify().ifPresent(v -> {
            int max = p.profile().quota().maxKeywordsPerVerify();
            List<String> kws =
                    sampleKeywords().subList(0, Math.min(max, sampleKeywords().size()));
            out.addAll(v.verify(trendContext(budget), new VerifyQuery(kws, "US", WEEK)));
        });
        p.series().ifPresent(s -> {
            TimeSeries ts = s.series(trendContext(budget), sampleKeywords().getFirst(), "US", WEEK);
            assertThat(ts.keyword()).isNotNull();
        });
        return out;
    }
}
