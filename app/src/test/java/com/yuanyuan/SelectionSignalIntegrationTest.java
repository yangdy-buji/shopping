package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.selection.api.SignalImportApi;
import com.yuanyuan.selection.api.TrendSourceAdminApi;
import com.yuanyuan.selection.api.TrendSourceAdminApi.SourceView;
import com.yuanyuan.selection.api.TrendSourceAdminApi.UpdateSourceCommand;
import com.yuanyuan.selection.application.SelectionSettings;
import com.yuanyuan.selection.application.SignalCollector;
import com.yuanyuan.selection.application.TrendSourceCatalog;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 热度信号采集（平台 SPI 计划 X1 验收，设计变更 platform-spi #600–#619），MySQL + Redis。YouTube 接入包与内存测试包（有授权合同的数据服务商）
 * 从正式产物 zip（target/payment-plugins）加载，YouTube 指向 trend-mock 容器；网页搜索来源经 AI 网关调 Claude 接入包，模型服务是进程内录制桩
 * {@link ClaudeApiStub}（服务端网页搜索应答）。不调用真实接口，不需要 key。
 *
 * <ul>
 *   <li>{@code oneSourceDownOthersContinue}：trend-mock 返回 503 → 当天 youtube FAILED（RETRYABLE），websearch、internal SUCCEEDED 且有信号；
 *   <li>{@code rerunSameDayIsIdempotent}：同一天跑两次，sel_signal 行数不变；YouTube 恢复后有 VIDEO 信号（包从 zip 加载、经运行时调用）；
 *   <li>{@code licensedVendorExpiredIsSkipped}：合同到期的 LICENSED_VENDOR 来源不调度、自动停用；
 *   <li>{@code manualImportDedup}：同一 CSV 导入两次只入一次；人工来源不被定时任务调用；
 *   <li>{@code budgetExhaustedStopsSource}：AI 网关超预算 → websearch FAILED（QUOTA_EXHAUSTED），其余照常。
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SelectionSignalIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final GenericContainer<?> TREND = SharedContainers.trendMock();
    static final String DISCOVER_TEXT =
            "{\"items\":[{\"subject\":\"neck fan\",\"kind\":\"PRODUCT_MENTION\",\"category\":\"outdoor\","
                    + "\"mentions\":4,\"productTitle\":\"Bladeless Neck Fan\",\"evidence\":[{\"url\":\"https://news.example.com/gifts\","
                    + "\"title\":\"Gift guide\",\"publisher\":\"News\"}]},{\"subject\":\"heated vest\",\"kind\":\"KEYWORD\",\"category\":\"\","
                    + "\"mentions\":2,\"productTitle\":\"\",\"evidence\":[]}]}";

    @DynamicPropertySource
    static void external(DynamicPropertyRegistry r) {
        TREND.start();
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:X1_TEST_ANTHROPIC_KEY");
        r.add("X1_TEST_ANTHROPIC_KEY", () -> "sk-ant-x1-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
        r.add("YOUTUBE_BASE_URL", () -> "http://" + TREND.getHost() + ":" + TREND.getMappedPort(12117) + "/youtube/v3");
        r.add("YOUTUBE_API_KEY_REF", () -> "env:X1_TEST_YOUTUBE_KEY");
        r.add("X1_TEST_YOUTUBE_KEY", () -> "x1-test-youtube-key");
        r.add("YOUTUBE_TIMEOUT_MS", () -> "5000");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @Autowired
    SignalCollector collector;

    @Autowired
    TrendSourceAdminApi sources;

    @Autowired
    SignalImportApi imports;

    @Autowired
    TrendSourceCatalog catalog;

    @Autowired
    SelectionSettings settings;

    @Autowired
    SpiInvoker spi;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    LocalDate today;

    @AfterAll
    void stopStub() {
        STUB.close();
        mock("/_mock/reset", "{}");
    }

    @BeforeEach
    void reset() {
        for (String f : List.of("selection.enabled", "selection.source.websearch", "agent.ai")) {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = ?")
                    .param(f)
                    .update();
        }
        flags.invalidate();
        config("agent.ai.role-budget.selector", "120");
        config("selection.websearch.queries", "best gifts 2026 gift guide");
        STUB.mode(ClaudeApiStub.Mode.OK);
        STUB.webSearchText(DISCOVER_TEXT);
        mock("/_mock/reset", "{}");
        jdbc.sql("DELETE FROM sel_signal").update();
        jdbc.sql("DELETE FROM sel_collect_run").update();
        catalog.refresh();
        today = settings.today();
        jdbc.sql("DELETE FROM search_query_stat").update();
        jdbc.sql("INSERT INTO search_query_stat (biz_date, query, search_count, zero_result_count, click_count) VALUES"
                        + " (?, 'neck fan', 40, 3, 9), (?, 'pet fountain', 12, 12, 0)")
                .params(today.minusDays(1), today.minusDays(2))
                .update();
        enable("youtube", true);
        enable("websearch", true);
        enable("internal", true);
    }

    @Test
    @Order(0)
    void packagesAreLoadedFromZipAndListedAsSources() {
        assertThat(spi.packages())
                .filteredOn(p -> p.code().equals("trend-youtube") || p.code().equals("test-trend-memory"))
                .hasSize(2)
                .allSatisfy(p -> assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE));
        assertThat(sources.listSources())
                .extracting(SourceView::code)
                .containsSubsequence("internal", "manual", "websearch")
                .contains("youtube", "memory");
        SourceView yt = view("youtube");
        assertThat(yt.platformDefault()).isFalse();
        assertThat(yt.compliance()).isEqualTo("OFFICIAL_API");
        assertThat(yt.capabilities()).containsExactly("TIME_SERIES", "VERIFY");
        assertThat(view("memory").compliance()).isEqualTo("LICENSED_VENDOR");
        // 包的类与私有依赖不在平台类加载器上（只经运行时调用）
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Class.forName(
                        "com.yuanyuan.plugin.trendyoutube.YoutubeTrendSource",
                        false,
                        getClass().getClassLoader()))
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    @Order(1)
    void oneSourceDownOthersContinue() {
        mock("/_mock/fault", "{\"status\":503}");
        List<SignalCollector.Outcome> out = collector.collect(today);
        assertThat(out).extracting(SignalCollector.Outcome::sourceCode).contains("youtube", "websearch", "internal");
        Map<String, Object> yt = run("youtube");
        assertThat(yt.get("status")).isEqualTo("FAILED");
        assertThat(yt.get("error_kind")).isEqualTo("RETRYABLE");
        assertThat(run("websearch").get("status")).isEqualTo("SUCCEEDED");
        assertThat(run("internal").get("status")).isEqualTo("SUCCEEDED");
        assertThat(signals("websearch")).isEqualTo(2);
        assertThat(signals("internal")).isGreaterThanOrEqualTo(2);
        assertThat(signals("youtube")).isZero();
        assertThat(view("youtube").lastStatus()).isEqualTo("FAILED");
        // 网页搜索经网关：一次一条审计，带服务端工具次数的花费
        Map<String, Object> call = jdbc.sql(
                        "SELECT * FROM agt_ai_call WHERE skill = 'trend.discover' ORDER BY created_at DESC LIMIT 1")
                .query()
                .singleRow();
        assertThat(call.get("outcome")).isEqualTo("OK");
        assertThat(call.get("role")).isEqualTo("selector");
        assertThat(STUB.messageRequests().getLast().body())
                .contains("web_search")
                .contains("\"max_uses\":3");
    }

    @Test
    @Order(2)
    void rerunSameDayIsIdempotent() {
        collector.collect(today);
        long first = total();
        assertThat(signals("youtube"))
                .as("youtube verifies today's top subjects")
                .isPositive();
        assertThat(jdbc.sql("SELECT DISTINCT kind FROM sel_signal WHERE source_code = 'youtube'")
                        .query(String.class)
                        .list())
                .containsExactly("VIDEO");
        collector.collect(today);
        assertThat(total()).isEqualTo(first);
        assertThat(run("internal").get("attempts")).isEqualTo(2);
    }

    @Test
    @Order(3)
    void licensedVendorExpiredIsSkipped() {
        sources.listSources();
        jdbc.sql(
                        "UPDATE sel_source_config SET enabled = 1, contract_no = 'C-1', contract_expires_at = ? WHERE source_code = 'memory'")
                .param(today.minusDays(1))
                .update();
        collector.collect(today);
        Map<String, Object> mem = run("memory");
        assertThat(mem.get("status")).isEqualTo("SKIPPED");
        assertThat(mem.get("error_kind")).isEqualTo("CONTRACT_EXPIRED");
        assertThat(signals("memory")).isZero();
        assertThat(view("memory").enabled()).isFalse();
        // 合同有效时照常调度
        jdbc.sql("UPDATE sel_source_config SET enabled = 1, contract_expires_at = ? WHERE source_code = 'memory'")
                .param(today.plusDays(60))
                .update();
        collector.collect(today);
        assertThat(run("memory").get("status")).isEqualTo("SUCCEEDED");
        assertThat(signals("memory")).isPositive();
        jdbc.sql("UPDATE sel_source_config SET enabled = 0 WHERE source_code = 'memory'")
                .update();
    }

    @Test
    @Order(4)
    void manualImportDedup() {
        String csv =
                "keyword,link,note\nmini projector,https://www.example.com/p,seen in 3 gift guides\nlunch box warmer,,\n";
        SignalImportApi.ImportResult first = imports.importCsv(9001, csv);
        assertThat(first.imported()).isEqualTo(2);
        SignalImportApi.ImportResult second = imports.importCsv(9001, csv);
        assertThat(second.imported()).isZero();
        assertThat(second.duplicates()).isEqualTo(2);
        assertThat(signals("manual")).isEqualTo(2);
        collector.collect(today);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM sel_collect_run WHERE source_code = 'manual'")
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(signals("manual")).isEqualTo(2);
    }

    @Test
    @Order(5)
    void budgetExhaustedStopsSource() {
        config("agent.ai.role-budget.selector", "0.000001");
        collector.collect(today);
        Map<String, Object> ws = run("websearch");
        assertThat(ws.get("status")).isEqualTo("FAILED");
        assertThat(ws.get("error_kind")).isEqualTo("QUOTA_EXHAUSTED");
        assertThat(run("internal").get("status")).isEqualTo("SUCCEEDED");
        assertThat(signals("websearch")).isZero();
    }

    @Test
    @Order(6)
    void flagOffSkipsEverythingAndBlocksWrites() {
        jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'selection.enabled'")
                .update();
        flags.invalidate();
        assertThat(collector.collect(today)).isEmpty();
        assertThat(total()).isZero();
        assertThat(sources.enabled()).isFalse();
    }

    // ---------------------------------------------------------------- 工具

    void enable(String code, boolean on) {
        SourceView v = view(code);
        if (v.enabled() == on) {
            return;
        }
        sources.updateSource(
                new UpdateSourceCommand(code, v.version(), on, true, BigDecimal.ONE, null, null, null, 9001));
    }

    SourceView view(String code) {
        return sources.listSources().stream()
                .filter(s -> s.code().equals(code))
                .findFirst()
                .orElseThrow();
    }

    Map<String, Object> run(String code) {
        return jdbc.sql("SELECT * FROM sel_collect_run WHERE biz_date = ? AND source_code = ?")
                .params(today, code)
                .query()
                .singleRow();
    }

    long signals(String code) {
        return jdbc.sql("SELECT COUNT(*) FROM sel_signal WHERE source_code = ?")
                .param(code)
                .query(Long.class)
                .single();
    }

    long total() {
        return jdbc.sql("SELECT COUNT(*) FROM sel_signal").query(Long.class).single();
    }

    void config(String key, String value) {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        sysConfig.invalidate();
    }

    static void mock(String path, String body) {
        URI uri = URI.create("http://" + TREND.getHost() + ":" + TREND.getMappedPort(12117) + path);
        try (HttpClient http = HttpClient.newHttpClient()) {
            http.send(
                    HttpRequest.newBuilder(uri)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
