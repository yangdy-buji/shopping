package com.yuanyuan.spi.tck.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.support.ParsedTicketWebhook;
import com.yuanyuan.spi.support.SidebarRequest;
import com.yuanyuan.spi.support.SupportCapability;
import com.yuanyuan.spi.support.SupportReasons;
import com.yuanyuan.spi.support.SupportToolProvider;
import com.yuanyuan.spi.support.TicketPort;
import com.yuanyuan.spi.support.WebhookRequest;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 客服工具契约的 TCK（平台 SPI 计划 M2 步骤 1）。包的 {@code <Code>SupportToolProviderTckTest} 继承本类，按自己的签名方式交出签好名的样本请求：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）：TICKET_READ / TICKET_WRITE / CONVERSATION_DELETE ↔ 工单端口，WEBHOOK / SIDEBAR ↔ webhook 端口，
 *       EXTERNAL_CALLS 不对应端口；webhook 端口必备
 *   <li>认识的事件标准化为 TICKET_CREATED / MESSAGE_CREATED，不认识的事件 {@code eventType = null}；模型 toString 不含邮箱
 *   <li>篡改过的请求（验签在解析之前）、超出时间窗、本连接密钥为空或没配：{@code INVALID_REQUEST}（{@link SupportReasons#SIGNATURE_INVALID}）
 *   <li>验签通过但不是合规负载：{@link SupportReasons#MALFORMED_PAYLOAD}；事件 id 超过 128、会话 id 超过 64、消息 id 超过 40：
 *       {@link SupportReasons#FIELD_TOO_LONG}（侧栏的会话 id 同样）
 *   <li>不声明 EXTERNAL_CALLS 的提供方（桩）：工单端口不访问外部，取会话为空、写操作重复调用不报错
 *   <li>凭证齐全时 health 为 UP，密钥为空时 DOWN，且 health 不访问外部系统
 * </ul>
 *
 * 时钟固定为 {@link #NOW}（{@code CallContext.clock()}），时间窗用例不依赖系统时间。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class SupportToolProviderTck extends PackageTck {

    /** 客服工具契约的能力 → 端口。 */
    public static final ContractSpec<SupportToolProvider> SPEC = ContractSpec.of(SupportToolProvider.class)
            .port(
                    "webhooks",
                    SupportToolProvider::webhooks,
                    names(SupportCapability.WEBHOOK, SupportCapability.SIDEBAR))
            .port(
                    "tickets",
                    SupportToolProvider::tickets,
                    names(
                            SupportCapability.TICKET_READ,
                            SupportCapability.TICKET_WRITE,
                            SupportCapability.CONVERSATION_DELETE))
            .capability(names(SupportCapability.EXTERNAL_CALLS))
            .build();

    /** TCK 的「现在」：上下文时钟固定在这一刻。 */
    public static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");

    /** 样本里的会话 id。 */
    public static final String TICKET_ID = "T-TCK-1";

    /** 样本里的客户邮箱（断言不出现在 toString 里）。 */
    public static final String CUSTOMER_EMAIL = "tck.buyer@example.test";

    /** 包要按自己的格式与签名方式交出的样本 webhook。 */
    public enum Sample {
        /** 新会话：会话 id {@link #TICKET_ID}，客户邮箱 {@link #CUSTOMER_EMAIL}。 */
        TICKET_CREATED,
        /** 坐席在会话 {@link #TICKET_ID} 里发的消息。 */
        AGENT_MESSAGE,
        /** 一个平台不关心的事件类型（如打标签）。 */
        UNKNOWN_TYPE,
        /** 事件 id 129 个字符。 */
        EVENT_ID_TOO_LONG,
        /** 会话 id 65 个字符。 */
        TICKET_ID_TOO_LONG,
        /** 消息 id 41 个字符。 */
        MESSAGE_ID_TOO_LONG,
        /** 签名正确，但请求体不是 JSON。 */
        MALFORMED
    }

    // ---------------------------------------------------------------- 包测试实现

    /** 齐全的凭证（测试值，如共享密钥）。 */
    protected abstract Map<String, String> credentials();

    /** 连接参数（时间窗等）。 */
    protected abstract Map<String, String> settings();

    /** 签名时间窗（{@link #settings()} 对应的值）。 */
    protected abstract Duration tolerance();

    /** 用 {@link #credentials()} 的密钥、在 {@code signedAt} 这一刻签好名的样本 webhook。 */
    protected abstract WebhookRequest signedWebhook(Sample sample, Instant signedAt);

    /** 签好名的侧栏请求（会话 id 为 {@code ticketId}）。 */
    protected abstract WebhookRequest signedSidebar(String ticketId, Instant signedAt);

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final SupportToolProvider provider() {
        List<SupportToolProvider> found = packageUnderTest().providers().stream()
                .filter(SupportToolProvider.class::isInstance)
                .map(SupportToolProvider.class::cast)
                .toList();
        assertThat(found).as("support tool providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    protected final CallContext ctx() {
        return ctx(credentials());
    }

    /** 时钟固定在 {@link #NOW} 的上下文（连接 {@code tck}、沙箱）。 */
    protected final CallContext ctx(Map<String, String> credentials) {
        CallContext base = TckCallContexts.of(credentials, settings());
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        return new CallContext(
                BizContext.of("vsmall.2c"),
                new ConnectionRef("tck", "", ConnectionRef.Environment.SANDBOX),
                base.credentials(),
                base.tokens(),
                CallBudget.unlimited(),
                settings(),
                Deadline.after(clock, Duration.ofMinutes(1)),
                clock);
    }

    // ---------------------------------------------------------------- 行为用例

    @Test
    public void knownEventsAreStandardisedAndTheEmailIsMasked() {
        ParsedTicketWebhook created =
                provider().webhooks().parseWebhook(ctx(), signedWebhook(Sample.TICKET_CREATED, NOW));
        assertThat(created.eventType()).isEqualTo("TICKET_CREATED");
        assertThat(created.ticketId()).isEqualTo(TICKET_ID);
        assertThat(created.channelEventId()).isNotBlank();
        assertThat(created.customerEmail()).isEqualTo(CUSTOMER_EMAIL);
        assertThat(created.toString()).doesNotContain(CUSTOMER_EMAIL);

        ParsedTicketWebhook message =
                provider().webhooks().parseWebhook(ctx(), signedWebhook(Sample.AGENT_MESSAGE, NOW));
        assertThat(message.eventType()).isEqualTo("MESSAGE_CREATED");
        assertThat(message.ticketId()).isEqualTo(TICKET_ID);
        assertThat(message.fromAgent()).isTrue();
    }

    @Test
    public void unknownEventTypesAreReturnedWithoutAStandardType() {
        ParsedTicketWebhook w = provider().webhooks().parseWebhook(ctx(), signedWebhook(Sample.UNKNOWN_TYPE, NOW));
        assertThat(w.eventType()).isNull();
        assertThat(w.rawType()).isNotBlank();
    }

    @Test
    public void tamperedRequestsAreRejectedBeforeParsing() {
        WebhookRequest good = signedWebhook(Sample.TICKET_CREATED, NOW);
        rejected(() -> provider().webhooks().parseWebhook(ctx(), tampered(good)), SupportReasons.SIGNATURE_INVALID);
        rejected(
                () -> provider().webhooks().parseWebhook(ctx(), new WebhookRequest(Map.of(), good.body())),
                SupportReasons.SIGNATURE_INVALID);
        WebhookRequest sidebar = signedSidebar(TICKET_ID, NOW);
        rejected(() -> provider().webhooks().verifySidebar(ctx(), tampered(sidebar)), SupportReasons.SIGNATURE_INVALID);
    }

    @Test
    public void requestsSignedOutsideTheTimeWindowAreRejected() {
        Duration beyond = tolerance().plusSeconds(1);
        rejected(
                () -> provider()
                        .webhooks()
                        .parseWebhook(ctx(), signedWebhook(Sample.TICKET_CREATED, NOW.minus(beyond))),
                SupportReasons.SIGNATURE_INVALID);
        rejected(
                () -> provider().webhooks().parseWebhook(ctx(), signedWebhook(Sample.TICKET_CREATED, NOW.plus(beyond))),
                SupportReasons.SIGNATURE_INVALID);
        assertThat(provider()
                        .webhooks()
                        .parseWebhook(ctx(), signedWebhook(Sample.TICKET_CREATED, NOW.minus(tolerance())))
                        .ticketId())
                .as("the edge of the window is still accepted")
                .isEqualTo(TICKET_ID);
    }

    @Test
    public void anEmptyOrMissingSecretRejectsEverything() {
        WebhookRequest good = signedWebhook(Sample.TICKET_CREATED, NOW);
        rejected(() -> provider().webhooks().parseWebhook(ctx(blanked()), good), SupportReasons.SIGNATURE_INVALID);
        rejected(() -> provider().webhooks().parseWebhook(ctx(Map.of()), good), SupportReasons.SIGNATURE_INVALID);
        rejected(
                () -> provider().webhooks().verifySidebar(ctx(Map.of()), signedSidebar(TICKET_ID, NOW)),
                SupportReasons.SIGNATURE_INVALID);
    }

    @Test
    public void fieldsLongerThanThePlatformColumnsAreRejected() {
        for (Sample s : List.of(Sample.EVENT_ID_TOO_LONG, Sample.TICKET_ID_TOO_LONG, Sample.MESSAGE_ID_TOO_LONG)) {
            rejected(
                    () -> provider().webhooks().parseWebhook(ctx(), signedWebhook(s, NOW)),
                    SupportReasons.FIELD_TOO_LONG);
        }
        rejected(
                () -> provider().webhooks().verifySidebar(ctx(), signedSidebar("y".repeat(65), NOW)),
                SupportReasons.FIELD_TOO_LONG);
        assertThat(provider()
                        .webhooks()
                        .verifySidebar(ctx(), signedSidebar("y".repeat(64), NOW))
                        .ticketId())
                .hasSize(64);
    }

    @Test
    public void signedButMalformedPayloadsAreRejected() {
        rejected(
                () -> provider().webhooks().parseWebhook(ctx(), signedWebhook(Sample.MALFORMED, NOW)),
                SupportReasons.MALFORMED_PAYLOAD);
    }

    @Test
    public void sidebarRequestsAreVerifiedAndMasked() {
        SidebarRequest r = provider().webhooks().verifySidebar(ctx(), signedSidebar(TICKET_ID, NOW));
        assertThat(r.ticketId()).isEqualTo(TICKET_ID);
        assertThat(r.toString()).doesNotContain(CUSTOMER_EMAIL);
    }

    @Test
    public void aStubTicketPortDoesNotCallOutAndRepeatsSafely() {
        Optional<TicketPort> tickets = provider().tickets();
        if (tickets.isEmpty() || provider().descriptor().declares(SupportCapability.EXTERNAL_CALLS.name())) {
            return; // 真实工具的工单端口由包自己的测试对着模拟服务验证
        }
        TicketPort port = tickets.get();
        assertThat(port.fetchTicket(ctx(), TICKET_ID)).isEmpty();
        Map<String, String> fields = new HashMap<>(Map.of("caseNo", "CS-TCK-1"));
        port.updateTicketFields(ctx(), TICKET_ID, fields, "fields-tck-1");
        port.updateTicketFields(ctx(), TICKET_ID, fields, "fields-tck-1");
        port.deleteConversation(ctx(), TICKET_ID, "delete-tck-1");
        port.deleteConversation(ctx(), TICKET_ID, "delete-tck-1");
    }

    @Test
    public void healthFollowsTheCredentialsWithoutCallingOut() {
        HealthStatus up = provider().health(ctx());
        assertThat(up.state()).isEqualTo(HealthStatus.State.UP);
        assertThat(provider().health(ctx(blanked())).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(provider().health(ctx(Map.of())).state()).isEqualTo(HealthStatus.State.DOWN);
    }

    // ---------------------------------------------------------------- 工具

    /** 请求体末尾多一个字节（任何对请求体签名的方式都会验签失败）。 */
    protected static WebhookRequest tampered(WebhookRequest r) {
        byte[] body = r.body();
        byte[] changed = Arrays.copyOf(body, body.length + 1);
        changed[body.length] = ' ';
        return new WebhookRequest(r.headers(), changed);
    }

    private Map<String, String> blanked() {
        Map<String, String> m = new HashMap<>();
        credentials().keySet().forEach(k -> m.put(k, ""));
        return m;
    }

    protected static void rejected(ThrowingCallable call, String reason) {
        SpiException e = catchThrowableOfType(SpiException.class, call);
        assertThat(e).as("expected INVALID_REQUEST(%s)", reason).isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(reason);
    }

    private static String[] names(SupportCapability... caps) {
        return Stream.of(caps).map(Enum::name).toArray(String[]::new);
    }
}
