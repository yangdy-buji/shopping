package com.yuanyuan.spi.tck.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailMessage;
import com.yuanyuan.spi.messaging.EmailPort;
import com.yuanyuan.spi.messaging.MessagingCapability;
import com.yuanyuan.spi.messaging.MessagingProvider;
import com.yuanyuan.spi.messaging.SendOutcome;
import com.yuanyuan.spi.messaging.SmsMessage;
import com.yuanyuan.spi.messaging.SmsPort;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 消息契约的 TCK（平台 SPI 计划 M1 步骤 1）。包的 {@code <Code>MessagingProviderTckTest} 继承本类，交出连接参数、凭证，并按场景让「供应商」应答
 * （SMTP 包用本模块的 {@link SmtpStubServer}）：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）：EMAIL / EMAIL_HTML / EMAIL_HEADERS ↔ 邮件端口，SMS ↔ 短信端口；声明了 EMAIL 就必须有 {@code email()}
 *   <li>受理返回 {@link SendOutcome.Accepted}，带供应商的消息 id
 *   <li>{@link SendOutcome.Rejected} 只用于终态拒绝，且说明里不含收件地址；临时故障（4xx、不可达）抛 {@code SpiException}，分类 RETRYABLE 或 RATE_LIMITED，
 *       鉴权失败 AUTH_FAILED；异常消息不含收件地址（用带地址的消息触发失败）
 *   <li>实现类、端口与 {@link EmailMessage} 的 {@code toString} 不含地址与正文
 *   <li>参数与凭证齐全时 health 为 UP、缺失时 DOWN，且 health 不连接供应商、不发信
 *   <li>声明了 SMS 的包（中国站 cn-#27）：短信端口按同样的场景受理、终态拒绝、临时故障，异常与说明不含手机号、正文与模板变量（验证码）
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class MessagingProviderTck extends PackageTck {

    /** 消息契约的能力 → 端口。 */
    public static final ContractSpec<MessagingProvider> SPEC = ContractSpec.of(MessagingProvider.class)
            .port(
                    "email",
                    MessagingProvider::email,
                    names(MessagingCapability.EMAIL, MessagingCapability.EMAIL_HTML, MessagingCapability.EMAIL_HEADERS))
            .port("sms", MessagingProvider::sms, names(MessagingCapability.SMS))
            .port("feedback", MessagingProvider::feedback, names(MessagingCapability.EMAIL_FEEDBACK))
            .build();

    /** TCK 用的收件地址：断言它不出现在异常消息、拒绝说明与 toString 里。 */
    public static final String RECIPIENT = "tck.private.person@example.test";

    /** TCK 用的正文：同上。 */
    public static final String BODY = "TCK private body 7781";

    /** TCK 用的手机号：同上（短信场景）。 */
    public static final String SMS_RECIPIENT = "+8613800138000";

    /** TCK 用的模板变量值（验证码）：同上。 */
    public static final String SMS_CODE = "552177";

    /** TCK 用的模板编码（通知模板编码）。 */
    public static final String SMS_TEMPLATE = "AUTH_OTP";

    /** 「供应商」要模拟的场景。 */
    public enum Scenario {
        /** 正常受理。 */
        OK,
        /** 终态拒绝（SMTP 为 RCPT 550）。 */
        REJECTED,
        /** 临时故障（SMTP 为 DATA 结束 454 限流）。 */
        TEMPORARY,
        /** 连不上。 */
        UNREACHABLE,
        /** 鉴权失败（SMTP 为 535）。 */
        AUTH_FAILED
    }

    // ---------------------------------------------------------------- 包测试实现

    /** 指向「供应商」的、齐全的连接参数。 */
    protected abstract Map<String, String> settings();

    /** 齐全的凭证（测试值；不需要凭证的连接返回空 Map）。 */
    protected abstract Map<String, String> credentials();

    /** 让「供应商」按场景应答（之后的每次发送都按这个场景）。 */
    protected abstract void simulate(Scenario scenario);

    /** 「供应商」已受理的消息数。 */
    protected abstract int deliveredCount();

    /** 「供应商」收到的连接或请求数（health 不应访问供应商）。 */
    protected abstract int contactCount();

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final MessagingProvider provider() {
        List<MessagingProvider> found = packageUnderTest().providers().stream()
                .filter(MessagingProvider.class::isInstance)
                .map(MessagingProvider.class::cast)
                .toList();
        assertThat(found).as("messaging providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    protected final CallContext ctx() {
        return TckCallContexts.of(credentials(), settings());
    }

    /** 带地址、主题、纯文本与 HTML、退订头的营销邮件。 */
    public static EmailMessage message() {
        return new EmailMessage(
                "TCK Person <" + RECIPIENT + ">",
                "TCK subject",
                BODY,
                "<p>" + BODY + "</p>",
                Map.of("List-Unsubscribe", "<https://tck.example.test/u?token=tck-token>"),
                true);
    }

    /** 带手机号、正文、模板编码与验证码变量的事务短信。 */
    public static SmsMessage smsMessage() {
        return new SmsMessage(SMS_RECIPIENT, BODY, false, SMS_TEMPLATE, Map.of("code", SMS_CODE));
    }

    private boolean sendsSms() {
        return provider().descriptor().declares(MessagingCapability.SMS.name());
    }

    private SmsPort sms() {
        return provider().sms().orElseThrow();
    }

    private boolean sendsEmail() {
        return provider().descriptor().declares(MessagingCapability.EMAIL.name());
    }

    private EmailPort email() {
        return provider().email().orElseThrow();
    }

    @Test
    public void descriptorDeclaresAChannelAndEmailHasItsPort() {
        MessagingProvider p = provider();
        assertThat(p.descriptor().declares(MessagingCapability.EMAIL.name())
                        || p.descriptor().declares(MessagingCapability.SMS.name()))
                .as("declares EMAIL or SMS")
                .isTrue();
        if (sendsEmail()) {
            assertThat(p.email()).as("EMAIL declared, email() present").isPresent();
        }
    }

    @Test
    public void acceptedCarriesTheProviderMessageId() {
        if (!sendsEmail()) {
            return;
        }
        simulate(Scenario.OK);
        int before = deliveredCount();
        SendOutcome outcome = email().send(ctx(), message());
        assertThat(outcome).isInstanceOf(SendOutcome.Accepted.class);
        assertThat(((SendOutcome.Accepted) outcome).providerMessageId()).isNotBlank();
        assertThat(deliveredCount()).isEqualTo(before + 1);
    }

    @Test
    public void terminalRejectionIsReturnedNotThrownAndHidesTheAddress() {
        if (!sendsEmail()) {
            return;
        }
        simulate(Scenario.REJECTED);
        SendOutcome outcome = email().send(ctx(), message());
        assertThat(outcome).isInstanceOf(SendOutcome.Rejected.class);
        SendOutcome.Rejected r = (SendOutcome.Rejected) outcome;
        assertThat(r.reasonCode()).isNotBlank();
        assertNoPersonalData(r.detail());
        assertNoPersonalData(r.toString());
    }

    @Test
    public void temporaryFailuresThrowRetryableWithoutTheAddress() {
        if (!sendsEmail()) {
            return;
        }
        SpiException temporary = sendError(Scenario.TEMPORARY);
        assertThat(temporary.kind()).isIn(SpiException.Kind.RETRYABLE, SpiException.Kind.RATE_LIMITED);
        assertNoPersonalData(temporary.getMessage());

        SpiException unreachable = sendError(Scenario.UNREACHABLE);
        assertThat(unreachable.kind()).as("unreachable").isEqualTo(SpiException.Kind.RETRYABLE);
        assertNoPersonalData(unreachable.getMessage());

        SpiException auth = sendError(Scenario.AUTH_FAILED);
        assertThat(auth.kind()).as("authentication failure").isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertNoPersonalData(auth.getMessage());
    }

    @Test
    public void toStringsDoNotLeakTheAddressOrTheBody() {
        MessagingProvider p = provider();
        assertNoPersonalData(p.toString());
        p.email().ifPresent(e -> assertNoPersonalData(e.toString()));
        p.sms().ifPresent(e -> assertNoPersonalData(e.toString()));
        assertNoPersonalData(message().toString());
        assertNoPersonalData(smsMessage().toString());
    }

    @Test
    public void smsDeclaredHasItsPortAndIsAccepted() {
        if (!sendsSms()) {
            return;
        }
        assertThat(provider().sms()).as("SMS declared, sms() present").isPresent();
        simulate(Scenario.OK);
        int before = deliveredCount();
        SendOutcome outcome = sms().send(ctx(), smsMessage());
        assertThat(outcome).isInstanceOf(SendOutcome.Accepted.class);
        assertThat(((SendOutcome.Accepted) outcome).providerMessageId()).isNotBlank();
        assertThat(deliveredCount()).isEqualTo(before + 1);
    }

    @Test
    public void smsTerminalRejectionIsReturnedAndHidesThePhone() {
        if (!sendsSms()) {
            return;
        }
        simulate(Scenario.REJECTED);
        SendOutcome outcome = sms().send(ctx(), smsMessage());
        assertThat(outcome).isInstanceOf(SendOutcome.Rejected.class);
        SendOutcome.Rejected r = (SendOutcome.Rejected) outcome;
        assertThat(r.reasonCode()).isNotBlank();
        assertNoPersonalData(r.detail());
        assertNoPersonalData(r.toString());
    }

    @Test
    public void smsTemporaryFailuresThrowRetryableWithoutThePhone() {
        if (!sendsSms()) {
            return;
        }
        SpiException temporary = smsError(Scenario.TEMPORARY);
        assertThat(temporary.kind()).isIn(SpiException.Kind.RETRYABLE, SpiException.Kind.RATE_LIMITED);
        assertNoPersonalData(temporary.getMessage());

        SpiException unreachable = smsError(Scenario.UNREACHABLE);
        assertThat(unreachable.kind()).as("unreachable").isEqualTo(SpiException.Kind.RETRYABLE);
        assertNoPersonalData(unreachable.getMessage());

        SpiException auth = smsError(Scenario.AUTH_FAILED);
        assertThat(auth.kind()).as("authentication failure").isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertNoPersonalData(auth.getMessage());
    }

    @Test
    public void healthFollowsTheConnectionWithoutContactingTheProvider() {
        simulate(Scenario.OK);
        int contacts = contactCount();
        MessagingProvider p = provider();
        assertThat(p.health(ctx()).state()).isEqualTo(HealthStatus.State.UP);
        assertThat(p.health(TckCallContexts.of(Map.of(), Map.of())).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(contactCount()).as("health must not contact the provider").isEqualTo(contacts);
    }

    // ---------------------------------------------------------------- 工具

    private SpiException sendError(Scenario s) {
        simulate(s);
        SpiException e = catchThrowableOfType(SpiException.class, () -> email().send(ctx(), message()));
        assertThat(e).as("send should throw SpiException for " + s).isNotNull();
        return e;
    }

    private SpiException smsError(Scenario s) {
        simulate(s);
        SpiException e = catchThrowableOfType(SpiException.class, () -> sms().send(ctx(), smsMessage()));
        assertThat(e).as("sms send should throw SpiException for " + s).isNotNull();
        return e;
    }

    protected static void assertNoPersonalData(String text) {
        if (text == null) {
            return;
        }
        assertThat(text)
                .doesNotContain(RECIPIENT)
                .doesNotContain("tck.private.person")
                .doesNotContain(BODY)
                .doesNotContain("tck-token")
                .doesNotContain(SMS_RECIPIENT)
                .doesNotContain("13800138000")
                .doesNotContain(SMS_CODE);
    }

    private static String[] names(MessagingCapability... caps) {
        return Stream.of(caps).map(Enum::name).toArray(String[]::new);
    }
}
