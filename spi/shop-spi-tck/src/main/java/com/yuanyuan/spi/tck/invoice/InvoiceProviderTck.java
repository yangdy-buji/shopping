package com.yuanyuan.spi.tck.invoice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.invoice.InvoiceCapability;
import com.yuanyuan.spi.invoice.InvoiceIssueRequest;
import com.yuanyuan.spi.invoice.InvoiceKind;
import com.yuanyuan.spi.invoice.InvoiceLine;
import com.yuanyuan.spi.invoice.InvoiceProvider;
import com.yuanyuan.spi.invoice.InvoiceReasons;
import com.yuanyuan.spi.invoice.InvoiceRedRequest;
import com.yuanyuan.spi.invoice.InvoiceResult;
import com.yuanyuan.spi.invoice.InvoiceStatus;
import com.yuanyuan.spi.invoice.InvoiceSubmission;
import com.yuanyuan.spi.invoice.InvoiceTitle;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.ai.AiModelProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 电子发票契约的 TCK（中国站 C3-4b，cn-#38）。包的 {@code <Code>InvoiceProviderTckTest} 继承本类，交出一个按场景应答的「开票服务」（录制服务器
 * {@link TaxStubServer}）：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）；ISSUE、QUERY 必须声明
 *   <li>开蓝票是受理（带请求号）；同一请求号服务商报重复时查到原流水号仍是受理；行税额照传不重算
 *   <li>查询：开具、开具中、失败（带原因）、查无（空）
 *   <li>服务商拒开是 {@link InvoiceSubmission.Rejected}（不抛），说明里不含购方信息
 *   <li>错误分类：5xx、断开 → RETRYABLE；鉴权 → AUTH_FAILED；开票读超时 → UNKNOWN_OUTCOME；查询读超时 → RETRYABLE；异常消息不含购方信息
 *   <li>声明了 RED 时红冲是受理
 *   <li>凭证不齐时 health 为 DOWN，齐全时 UP，且 health 不访问外部服务
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class InvoiceProviderTck extends PackageTck {

    /** 发票契约的能力 → 端口。 */
    public static final ContractSpec<InvoiceProvider> SPEC = ContractSpec.of(InvoiceProvider.class)
            .port("invoices", InvoiceProvider::invoices, InvoiceCapability.ISSUE.name(), InvoiceCapability.QUERY.name())
            .port("red", InvoiceProvider::red, InvoiceCapability.RED.name())
            .port("callbacks", InvoiceProvider::callbacks, InvoiceCapability.CALLBACK.name())
            .capability(InvoiceCapability.SPECIAL.name())
            .build();

    public static final Currency CNY = Currency.getInstance("CNY");

    /** 购方标记：toString、异常消息、拒绝说明里不得出现。 */
    public static final String BUYER_NAME = "TCK购方名称甲";

    public static final String BUYER_TAX_NO = "91330100TCK000001X";

    public static final String BUYER_MOBILE = "13900007777";

    /** 「开票服务」在 OK / DUPLICATE 场景下给出的流水号与发票号码。 */
    public static final String SERIAL = "TCKSERIAL000000001";

    public static final String INVOICE_NO = "26330000000000000001";

    /** FAILED 场景的失败原因（服务商原文）。 */
    public static final String FAIL_CAUSE = "TCK开具失败原因";

    /** 「开票服务」要模拟的场景。 */
    public enum Scenario {
        /** 开票受理（流水号 {@link #SERIAL}）；查询为已开具（{@link #INVOICE_NO}）；红冲受理。 */
        OK,
        /** 查询为开具中。 */
        PROCESSING,
        /** 查询为开具失败（{@link #FAIL_CAUSE}）。 */
        FAILED,
        /** 查询查无此请求号。 */
        NOT_FOUND,
        /** 开票报“请求号重复”；按请求号查询得到流水号 {@link #SERIAL}、已开具。 */
        DUPLICATE,
        /** 开票被明确拒绝：购方税号不合格（原因码 {@link InvoiceReasons#BUYER_INVALID}）。 */
        REJECTED,
        /** 凭证无效（签名不对、token 失效）。 */
        AUTH_FAILED,
        /** 5xx 或服务商“系统繁忙”。 */
        SERVER_ERROR
    }

    private TaxStubServer server;

    // ---------------------------------------------------------------- 包测试实现

    /** 指向录制服务器的连接参数；{@code timeout} 为包内单次请求的读超时。 */
    protected abstract Map<String, String> settings(String baseUrl, Duration timeout);

    /** 齐全的凭证（测试值）。 */
    protected abstract Map<String, String> credentials();

    /** 按场景应答一个请求（换 token、开票、查询、红冲）。 */
    protected abstract Response respond(Request request, Scenario scenario);

    /** 这个请求是换 token 的请求（不计入业务请求数）。 */
    protected boolean isTokenRequest(Request request) {
        return false;
    }

    /** 这个开票请求里各行的税额（按行序，两位小数的字符串）。 */
    protected abstract List<String> sentLineTaxAmounts(Request issueRequest);

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final InvoiceProvider provider() {
        List<InvoiceProvider> found = packageUnderTest().providers().stream()
                .filter(InvoiceProvider.class::isInstance)
                .map(InvoiceProvider.class::cast)
                .toList();
        assertThat(found).as("invoice providers registered in the package").hasSize(1);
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

    /** 业务请求（不含换 token）。 */
    protected final List<Request> businessRequests() {
        return server().requests().stream().filter(r -> !isTokenRequest(r)).toList();
    }

    /** 两行的蓝票请求：13% 与 9%，税额是平台拆好的（故意与“单价 × 数量”重算的结果差一分，包照传即可）。 */
    public static InvoiceIssueRequest issueRequest(String requestNo) {
        return new InvoiceIssueRequest(
                requestNo,
                InvoiceKind.DIGITAL_ORDINARY,
                InvoiceTitle.company(BUYER_NAME, BUYER_TAX_NO, BUYER_MOBILE, null),
                List.of(
                        new InvoiceLine(
                                "保温杯",
                                "1070101010100000000",
                                "500ml",
                                "个",
                                new BigDecimal("3"),
                                Money.of("100.00", CNY),
                                new BigDecimal("0.13"),
                                Money.of("11.50", CNY)),
                        new InvoiceLine(
                                "运输服务",
                                "3010101020101000000",
                                null,
                                null,
                                BigDecimal.ONE,
                                Money.of("10.90", CNY),
                                new BigDecimal("0.09"),
                                Money.of("0.90", CNY))),
                "TCK",
                Instant.parse("2026-12-03T02:00:00Z"));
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
    public void descriptorDeclaresIssueAndQuery() {
        InvoiceProvider p = provider();
        assertThat(p.descriptor().code()).isNotBlank();
        assertThat(p.descriptor().contractMajor()).isEqualTo(1);
        assertThat(p.descriptor().declares(InvoiceCapability.ISSUE.name())).isTrue();
        assertThat(p.descriptor().declares(InvoiceCapability.QUERY.name())).isTrue();
    }

    @Test
    public void issueIsAcceptedAndPassesLineTaxThrough() {
        InvoiceSubmission s = provider().invoices().issue(ctx(), issueRequest("TCK-ISSUE-1"));
        assertThat(s).isInstanceOf(InvoiceSubmission.Accepted.class);
        assertThat(s.requestNo()).isEqualTo("TCK-ISSUE-1");
        assertThat(businessRequests()).hasSize(1);
        assertThat(sentLineTaxAmounts(businessRequests().getFirst()))
                .as("line tax is the platform's split, not recomputed")
                .containsExactly("11.50", "0.90");
        assertThat(businessRequests().getFirst().body()).contains("TCK-ISSUE-1");
    }

    @Test
    public void duplicateRequestNumberIsStillAccepted() {
        scenario(Scenario.DUPLICATE);
        InvoiceSubmission s = provider().invoices().issue(ctx(), issueRequest("TCK-DUP-1"));
        assertThat(s).as("same request number → the same invoice").isInstanceOf(InvoiceSubmission.Accepted.class);
        assertThat(((InvoiceSubmission.Accepted) s).providerSerialNo()).isEqualTo(SERIAL);
    }

    @Test
    public void queryMapsTheOutcome() {
        Optional<InvoiceResult> issued = provider().invoices().query(ctx(), "TCK-Q-1");
        assertThat(issued).isPresent();
        assertThat(issued.get().requestNo()).isEqualTo("TCK-Q-1");
        assertThat(issued.get().status()).isEqualTo(InvoiceStatus.ISSUED);
        assertThat(issued.get().invoiceNo()).isEqualTo(INVOICE_NO);

        scenario(Scenario.PROCESSING);
        assertThat(provider().invoices().query(ctx(), "TCK-Q-1"))
                .get()
                .extracting(InvoiceResult::status)
                .isEqualTo(InvoiceStatus.PROCESSING);

        scenario(Scenario.FAILED);
        InvoiceResult failed = provider().invoices().query(ctx(), "TCK-Q-1").orElseThrow();
        assertThat(failed.status()).isEqualTo(InvoiceStatus.FAILED);
        assertThat(failed.failReason()).contains(FAIL_CAUSE);

        scenario(Scenario.NOT_FOUND);
        assertThat(provider().invoices().query(ctx(), "TCK-Q-1"))
                .as("unknown request number")
                .isEmpty();
    }

    @Test
    public void rejectionIsAResultWithoutBuyerData() {
        scenario(Scenario.REJECTED);
        InvoiceSubmission s = provider().invoices().issue(ctx(), issueRequest("TCK-REJ-1"));
        assertThat(s).isInstanceOf(InvoiceSubmission.Rejected.class);
        InvoiceSubmission.Rejected r = (InvoiceSubmission.Rejected) s;
        assertThat(r.reasonCode()).isEqualTo(InvoiceReasons.BUYER_INVALID);
        assertNoBuyerData(String.valueOf(r.message()));
        assertNoBuyerData(r.toString());
    }

    @Test
    public void errorsAreClassified() {
        scenario(Scenario.SERVER_ERROR);
        assertThat(issueError(ctx()).kind()).isEqualTo(SpiException.Kind.RETRYABLE);
        scenario(Scenario.AUTH_FAILED);
        assertThat(issueError(ctx()).kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);

        server().clear();
        server().respondWith(r -> isTokenRequest(r) ? respond(r, Scenario.OK) : Response.drop());
        assertThat(issueError(ctx()).kind()).as("network error").isEqualTo(SpiException.Kind.RETRYABLE);

        server().clear();
        server().respondWith(r -> isTokenRequest(r)
                ? respond(r, Scenario.OK)
                : respond(r, Scenario.OK).delayed(Duration.ofMillis(1500)));
        assertThat(issueError(ctx(credentials(), Duration.ofMillis(300))).kind())
                .as("issue read timeout: the invoice may have been accepted")
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        SpiException q = catchThrowableOfType(
                SpiException.class,
                () -> provider().invoices().query(ctx(credentials(), Duration.ofMillis(300)), "TCK-Q-2"));
        assertThat(q).as("query read timeout").isNotNull();
        assertThat(q.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }

    @Test
    public void errorMessagesDoNotCarryBuyerData() {
        for (Scenario s : List.of(Scenario.SERVER_ERROR, Scenario.AUTH_FAILED)) {
            scenario(s);
            assertNoBuyerData(String.valueOf(issueError(ctx()).getMessage()));
        }
    }

    @Test
    public void redIsAcceptedWhenDeclared() {
        InvoiceProvider p = provider();
        if (!p.descriptor().declares(InvoiceCapability.RED.name())) {
            assertThat(p.red()).isEmpty();
            return;
        }
        InvoiceSubmission s = p.red()
                .orElseThrow()
                .reverse(
                        ctx(),
                        new InvoiceRedRequest(
                                "TCK-RED-1",
                                "TCK-ISSUE-1",
                                INVOICE_NO,
                                InvoiceRedRequest.Reason.RETURN,
                                Instant.parse("2026-12-03T03:00:00Z")));
        assertThat(s).isInstanceOf(InvoiceSubmission.Accepted.class);
        assertThat(s.requestNo()).isEqualTo("TCK-RED-1");
        assertThat(businessRequests()).isNotEmpty();
    }

    @Test
    public void healthFollowsCredentialsWithoutCallingTheService() {
        InvoiceProvider p = provider();
        assertThat(p.health(ctx()).state()).isEqualTo(HealthStatus.State.UP);
        assertThat(p.health(ctx(Map.of(), Duration.ofSeconds(2))).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(server().requests()).isEmpty();
    }

    // ---------------------------------------------------------------- 工具

    protected static void assertNoBuyerData(String text) {
        assertThat(text).doesNotContain(BUYER_NAME).doesNotContain(BUYER_TAX_NO).doesNotContain(BUYER_MOBILE);
    }

    private SpiException issueError(CallContext ctx) {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().invoices().issue(ctx, issueRequest("TCK-ERR-1")));
        assertThat(e).as("issue should throw SpiException").isNotNull();
        return e;
    }
}
