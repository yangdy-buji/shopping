package com.yuanyuan.channel.messaging.application;

import com.yuanyuan.channel.messaging.api.MailFeedbackApi;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.events.channel.messaging.ChannelMailFeedbackEvent;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.FeedbackBatch;
import com.yuanyuan.spi.messaging.FeedbackRequest;
import com.yuanyuan.spi.messaging.MailFeedback;
import com.yuanyuan.spi.messaging.MessagingProvider;
import com.yuanyuan.spi.runtime.SpiInvoker;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link MailFeedbackApi} 的实现：按 code 与连接定向调用接入包的回调端口（{@code byCode(code).connection(id)}，不看业务身份上的绑定，与支付 webhook
 * 相同），验签通过后在一个事务里为每个地址发布 {@link ChannelMailFeedbackEvent}（事件发布登记与业务同事务落库，监听失败由 worker 补投）。
 *
 * <p>指标 {@code shop_messaging_feedback_total{provider, type = HARD_BOUNCE | COMPLAINT | ignored | invalid | error}}，不含地址；告警按它算退信、投诉条数。
 * 日志只有提供方、回调 id、事件类型与条数。
 */
@Service
class MailFeedbackService implements MailFeedbackApi {

    private static final Logger log = LoggerFactory.getLogger(MailFeedbackService.class);
    private static final Pattern CODE = Pattern.compile("^[a-z0-9-]{1,32}$");
    /** Micrometer 名（Prometheus 导出为 shop_messaging_feedback_total）。 */
    static final String METRIC = "shop_messaging_feedback";

    private final ObjectProvider<SpiInvoker> invoker;
    private final ApplicationEventPublisher publisher;
    private final TransactionTemplate tx;
    private final MeterRegistry meters;
    private final Clock clock;

    MailFeedbackService(
            ObjectProvider<SpiInvoker> invoker,
            ApplicationEventPublisher publisher,
            TransactionTemplate tx,
            MeterRegistry meters,
            ObjectProvider<Clock> clock) {
        this.invoker = invoker;
        this.publisher = publisher;
        this.tx = tx;
        this.meters = meters;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public FeedbackAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        String code = provider == null ? "" : provider.toLowerCase(Locale.ROOT);
        if (!CODE.matcher(code).matches() || connectionId == null || connectionId.isBlank()) {
            count(code, "invalid");
            throw invalid();
        }
        SpiInvoker spi = invoker.getIfAvailable();
        if (spi == null) {
            count(code, "error");
            throw unavailable();
        }
        FeedbackBatch batch;
        try {
            batch = spi.provider(MessagingProvider.class, BizContext.of(SiteIdentity.code()))
                    .byCode(code)
                    .connection(connectionId)
                    .call((p, ctx) -> p.feedback()
                            .orElseThrow(() -> SpiException.unsupported("feedback"))
                            .parse(ctx, new FeedbackRequest(headers, body)));
        } catch (SpiException e) {
            if (e.kind() == SpiException.Kind.INVALID_REQUEST) {
                // 验签失败，或连接不存在 / 不属于该提供方：一律按验签失败拒绝，不暴露连接是否存在
                log.warn("mail feedback rejected: provider={} connection={} {}", code, connectionId, e.getMessage());
                count(code, "invalid");
                throw invalid();
            }
            log.warn("mail feedback unavailable: provider={} {} {}", code, e.kind(), e.getMessage());
            count(code, "error");
            throw unavailable();
        }
        if (batch.items().isEmpty()) {
            count(code, "ignored");
            return new FeedbackAck(code, batch.eventId(), "IGNORED", 0);
        }
        FeedbackBatch parsed = batch;
        tx.executeWithoutResult(s -> {
            for (MailFeedback item : parsed.items()) {
                publisher.publishEvent(new ChannelMailFeedbackEvent(
                        DomainEvent.newEventId(),
                        code + ":" + parsed.eventId(),
                        clock.instant(),
                        code,
                        parsed.eventId(),
                        item.type().name(),
                        Hashes.emailHash(item.address()),
                        item.providerMessageId(),
                        BizCoded.NONE));
            }
        });
        parsed.items().forEach(i -> count(code, i.type().name()));
        log.info(
                "mail feedback published: provider={} event={} type={} count={}",
                code,
                parsed.eventId(),
                parsed.eventType(),
                parsed.items().size());
        return new FeedbackAck(
                code, parsed.eventId(), "PUBLISHED", parsed.items().size());
    }

    private void count(String provider, String type) {
        meters.counter(METRIC, "provider", provider.isEmpty() ? "none" : provider, "type", type)
                .increment();
    }

    /** 包不可用、被停用、超时：web-hook 回 503（错误类别 UNAVAILABLE），供应商稍后重投。 */
    private static BizException unavailable() {
        return new BizException(
                MessagingError.CHANNEL_EMAIL_UNAVAILABLE, MessagingError.CHANNEL_EMAIL_UNAVAILABLE.defaultMessage());
    }

    private static BizException invalid() {
        return new BizException(
                MessagingError.CHANNEL_MESSAGING_WEBHOOK_SIGNATURE_INVALID,
                MessagingError.CHANNEL_MESSAGING_WEBHOOK_SIGNATURE_INVALID.defaultMessage());
    }
}
