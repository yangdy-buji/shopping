package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.RawWebhook;
import com.yuanyuan.spi.supply.SupplierEvent;
import com.yuanyuan.spi.supply.VerifiedMessage;
import com.yuanyuan.spi.supply.WebhookPort;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.api.SupplyInboxApi;
import com.yuanyuan.supply.infrastructure.InboxRepository;
import com.yuanyuan.supply.infrastructure.InboxRepository.InboxRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.ConnectionRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Webhook 收件箱（卡 S3 步骤 6；评审页 B2）：{@link #receive} 验签 → 先写收件箱（去重键唯一）→ 应答；{@link #runDue()} 由 worker 任务
 * supply.inbox-consume 每 10 秒调用：事务外经接入包 {@code parse}，再在一个事务里按事件分派（{@link SupplierEventHandler}）并标记已处理。
 *
 * <p>原始报文可能含收件人信息：以 AES-GCM 密文存 {@code payload_enc}（同物流渠道收件箱的做法），日志不打报文；超大报文转对象存储暂不做
 * （payload_s3_key 预留，platform-spi #335）。请求头不落库：接入包的 {@code parse} 只用报文体与去重键。
 */
@Service
public class SupplyInboxService implements SupplyInboxApi {

    private static final Logger log = LoggerFactory.getLogger(SupplyInboxService.class);

    static final Duration LEASE = Duration.ofMinutes(2);
    static final int MAX_ATTEMPTS = 10;

    private final InboxRepository inbox;
    private final SupplierRepository suppliers;
    private final SupplierCalls calls;
    private final SupplierEventHandler handler;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    SupplyInboxService(
            InboxRepository inbox,
            SupplierRepository suppliers,
            SupplierCalls calls,
            SupplierEventHandler handler,
            SupplyExceptions exceptions,
            SupplySettings settings,
            @Lazy SecretCipher cipher,
            IdGenerator ids,
            Clock clock,
            PlatformTransactionManager txm) {
        this.inbox = inbox;
        this.suppliers = suppliers;
        this.calls = calls;
        this.handler = handler;
        this.exceptions = exceptions;
        this.settings = settings;
        this.cipher = cipher;
        this.ids = ids;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    private record Verified(VerifiedMessage message, byte[] ack) {}

    @Override
    public InboxAck receive(String providerCode, String connectionId, Map<String, String> headers, byte[] body) {
        if (!settings.enabled()) {
            throw new BizException(SupplyError.SUP_WEBHOOK_NOT_FOUND);
        }
        ConnectionRow conn = suppliers
                .findConnectionById(connectionId)
                .filter(c -> "ACTIVE".equals(c.status()))
                .orElseThrow(() -> new BizException(SupplyError.SUP_WEBHOOK_NOT_FOUND));
        SupplierRow supplier = suppliers
                .findSupplier(conn.supplierId())
                .filter(s -> s.providerCode().equals(providerCode))
                .orElseThrow(() -> new BizException(SupplyError.SUP_WEBHOOK_NOT_FOUND));
        Instant now = clock.instant();
        RawWebhook raw = new RawWebhook(headers, body, now);
        Verified v;
        try {
            v = calls.call(providerCode, connectionId, null, (p, ctx) -> {
                WebhookPort port = p.webhooks().orElseThrow(() -> SpiException.unsupported("webhooks"));
                return new Verified(port.verify(ctx, raw), port.ackBody());
            });
        } catch (SpiException e) {
            switch (e.kind()) {
                case INVALID_REQUEST, AUTH_FAILED -> {
                    log.warn(
                            "supply webhook rejected: provider={} connection={} {}",
                            providerCode,
                            connectionId,
                            e.kind());
                    throw new BizException(SupplyError.SUP_WEBHOOK_SIGNATURE_INVALID);
                }
                case UNSUPPORTED -> throw new BizException(SupplyError.SUP_WEBHOOK_NOT_FOUND);
                default -> {
                    log.warn(
                            "supply webhook unavailable: provider={} connection={} {}",
                            providerCode,
                            connectionId,
                            e.kind());
                    throw new BizException(SupplyError.SUP_WEBHOOK_UNAVAILABLE);
                }
            }
        }
        VerifiedMessage m = v.message();
        boolean inserted = inbox.insert(
                ids.nextId(),
                supplier.id(),
                providerCode,
                connectionId,
                m.dedupKey(),
                m.topic() == null ? null : m.topic().name(),
                cipher.encrypt(m.body()),
                m.body().length,
                now);
        if (!inserted) {
            log.info("supply webhook duplicate: connection={} key={}", connectionId, m.dedupKey());
        }
        return new InboxAck(!inserted, v.ack());
    }

    // ---------------------------------------------------------------- 消费

    /** 消费到期的收件；总开关关闭时不做。返回处理条数。 */
    public int runDue() {
        if (!settings.enabled()) {
            return 0;
        }
        List<Long> due = inbox.due(clock.instant(), 100);
        for (Long id : due) {
            try {
                consume(id);
            } catch (RuntimeException e) {
                log.error("supply inbox {} consume failed", id, e);
            }
        }
        return due.size();
    }

    void consume(long id) {
        Optional<InboxRow> found = inbox.find(id);
        if (found.isEmpty() || !"RECEIVED".equals(found.get().status())) {
            return;
        }
        InboxRow row = found.get();
        Instant now = clock.instant();
        if (inbox.claim(id, row.version(), now.plus(LEASE)) == 0) {
            return;
        }
        List<SupplierEvent> parsed;
        try {
            byte[] body = cipher.decrypt(row.payloadEnc());
            VerifiedMessage msg = new VerifiedMessage(
                    row.dedupKey(),
                    row.topic() == null ? null : EventTopic.valueOf(row.topic()),
                    body,
                    Map.of(),
                    row.receivedAt());
            parsed = calls.call(
                    row.providerCode(),
                    row.connectionId(),
                    null,
                    (p, ctx) -> p.webhooks()
                            .orElseThrow(() -> SpiException.unsupported("webhooks"))
                            .parse(ctx, msg));
        } catch (SpiException e) {
            retryOrFail(row, "parse " + e.kind());
            return;
        }
        try {
            String note = tx.execute(s -> {
                String n = handler.handle(row, parsed);
                inbox.markProcessed(id, n, clock.instant());
                return n;
            });
            log.debug("supply inbox {} processed: {}", id, note);
        } catch (RuntimeException e) {
            log.warn("supply inbox {} handling failed", id, e);
            retryOrFail(row, e.getClass().getSimpleName());
        }
    }

    private void retryOrFail(InboxRow row, String error) {
        Instant now = clock.instant();
        if (row.attempt() + 1 >= MAX_ATTEMPTS) {
            tx.executeWithoutResult(s -> {
                inbox.markFailed(row.id(), error, now);
                exceptions.open(
                        row.supplierId(),
                        SupplyExceptions.INBOX_FAILED,
                        SupplyExceptions.REF_INBOX,
                        String.valueOf(row.id()),
                        error,
                        "inbox message failed " + MAX_ATTEMPTS + " times");
            });
            return;
        }
        inbox.markRetry(
                row.id(), error, now.plus(PurchaseOrderSubmitter.backoffFor(row.attempt(), Duration.ofHours(1))));
    }
}
