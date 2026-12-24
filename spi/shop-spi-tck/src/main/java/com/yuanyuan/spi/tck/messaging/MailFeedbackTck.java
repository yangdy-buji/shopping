package com.yuanyuan.spi.tck.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.FeedbackBatch;
import com.yuanyuan.spi.messaging.FeedbackPort;
import com.yuanyuan.spi.messaging.FeedbackRequest;
import com.yuanyuan.spi.messaging.MailFeedback;
import com.yuanyuan.spi.messaging.MessagingCapability;
import com.yuanyuan.spi.messaging.MessagingProvider;
import com.yuanyuan.spi.messaging.MessagingReasons;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 消息契约 1.1 回调端口的 TCK（退信与投诉）。声明了 {@code EMAIL_FEEDBACK} 的包写一个 {@code <Code>MailFeedbackTckTest} 继承本类，交出凭证、参数，
 * 并按场景给出「供应商」签好名的回调请求：
 *
 * <ul>
 *   <li>声明了 {@code EMAIL_FEEDBACK} 就有 {@code feedback()}（能力与端口一致由基类 {@link MessagingProviderTck#SPEC} 检查）
 *   <li>签好名的硬退信 → 一条 {@link MailFeedback.Type#HARD_BOUNCE}，地址即 {@link #RECIPIENT}；投诉 → {@link MailFeedback.Type#COMPLAINT}
 *   <li>验签通过但不需处理的事件（送达、软退信……）→ 空的 items，不抛异常
 *   <li>篡改正文、签名密钥不对、没有签名：{@code INVALID_REQUEST} + {@link MessagingReasons#FEEDBACK_SIGNATURE_INVALID}，异常消息不含收件地址
 *   <li>{@link MailFeedback}、{@link FeedbackBatch} 的 {@code toString} 不含收件地址；没有凭证与参数时 health 为 DOWN
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class MailFeedbackTck extends PackageTck {

    /** 回调里的收件地址：断言它不出现在异常消息与 toString 里。 */
    public static final String RECIPIENT = MessagingProviderTck.RECIPIENT;

    /** 要「供应商」签名的回调种类。 */
    public enum Kind {
        /** 永久退信。 */
        HARD_BOUNCE,
        /** 投诉（标为垃圾邮件）。 */
        COMPLAINT,
        /** 验签通过但不需处理（送达或软退信）。 */
        IGNORED
    }

    // ---------------------------------------------------------------- 包测试实现

    /** 齐全的凭证（含签名密钥的测试值）。 */
    protected abstract Map<String, String> credentials();

    /** 连接参数（没有时返回空 Map）。 */
    protected abstract Map<String, String> settings();

    /** 用 {@link #credentials()} 里的密钥签好名、收件地址为 {@link #RECIPIENT} 的回调请求（时间戳为当前时间）。 */
    protected abstract FeedbackRequest signed(Kind kind);

    /** 用另一把密钥签名的硬退信回调。 */
    protected abstract FeedbackRequest signedWithWrongKey();

    /** 不带签名的硬退信回调（去掉签名头或签名字段）。 */
    protected abstract FeedbackRequest unsigned();

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(MessagingProviderTck.SPEC);
    }

    protected final MessagingProvider provider() {
        List<MessagingProvider> found = packageUnderTest().providers().stream()
                .filter(MessagingProvider.class::isInstance)
                .map(MessagingProvider.class::cast)
                .filter(p -> p.descriptor().declares(MessagingCapability.EMAIL_FEEDBACK.name()))
                .toList();
        assertThat(found).as("messaging providers declaring EMAIL_FEEDBACK").hasSize(1);
        return found.getFirst();
    }

    protected final CallContext ctx() {
        return TckCallContexts.of(credentials(), settings());
    }

    private FeedbackPort port() {
        return provider().feedback().orElseThrow();
    }

    @Test
    public void declaresFeedbackAndHasThePort() {
        assertThat(provider().feedback())
                .as("EMAIL_FEEDBACK declared, feedback() present")
                .isPresent();
    }

    @Test
    public void hardBounceIsParsed() {
        FeedbackBatch batch = port().parse(ctx(), signed(Kind.HARD_BOUNCE));
        assertThat(batch.eventId()).isNotBlank();
        assertThat(batch.items()).hasSize(1);
        assertThat(batch.items().getFirst().type()).isEqualTo(MailFeedback.Type.HARD_BOUNCE);
        assertThat(batch.items().getFirst().address()).isEqualToIgnoringCase(RECIPIENT);
        assertThat(batch.toString()).doesNotContain(RECIPIENT);
        assertThat(batch.items().getFirst().toString()).doesNotContain(RECIPIENT);
    }

    @Test
    public void complaintIsParsed() {
        FeedbackBatch batch = port().parse(ctx(), signed(Kind.COMPLAINT));
        assertThat(batch.items()).hasSize(1);
        assertThat(batch.items().getFirst().type()).isEqualTo(MailFeedback.Type.COMPLAINT);
        assertThat(batch.items().getFirst().address()).isEqualToIgnoringCase(RECIPIENT);
    }

    @Test
    public void otherEventsAreIgnoredNotRejected() {
        FeedbackBatch batch = port().parse(ctx(), signed(Kind.IGNORED));
        assertThat(batch.items()).isEmpty();
    }

    @Test
    public void tamperedBodyIsRejectedWithoutTheAddress() {
        FeedbackRequest good = signed(Kind.HARD_BOUNCE);
        byte[] body = good.body();
        body[body.length / 2] = (byte) (body[body.length / 2] ^ 0x01);
        assertInvalid(new FeedbackRequest(good.headers(), body));
    }

    @Test
    public void wrongKeyIsRejected() {
        assertInvalid(signedWithWrongKey());
    }

    @Test
    public void unsignedIsRejected() {
        assertInvalid(unsigned());
    }

    @Test
    public void healthIsUpOnlyWithTheConnectionConfigured() {
        assertThat(provider().health(ctx()).state()).isEqualTo(HealthStatus.State.UP);
        CallContext empty = TckCallContexts.of(Map.of(), Map.of());
        assertThat(provider().health(empty).state()).isEqualTo(HealthStatus.State.DOWN);
    }

    private void assertInvalid(FeedbackRequest request) {
        SpiException e = catchThrowableOfType(SpiException.class, () -> port().parse(ctx(), request));
        assertThat(e).as("rejected").isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(MessagingReasons.FEEDBACK_SIGNATURE_INVALID);
        assertThat(e.getMessage()).doesNotContain(RECIPIENT);
    }
}
