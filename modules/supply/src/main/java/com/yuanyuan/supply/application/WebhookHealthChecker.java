package com.yuanyuan.supply.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.SupplyProfile;
import com.yuanyuan.supply.infrastructure.InboxRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Webhook 健康（worker supply.webhook-health 每小时；供应链页「对账 → Webhook 健康」）：启用连接的提供方声明的推送主题里，超过
 * sys_config {@code supply.webhook.stale-after}（缺省 PT6H）没收到报文的（从没收到过的以连接上次重新登记或建连接时间起算），重新 {@code register}
 * 回调并开工单 WEBHOOK_STALE（同一连接只一张未结）。回调地址 = {@code shop.supply.webhook-base-url} + {@code /webhooks/supply/<提供方>/<连接>}；
 * 没配置时不登记、只开工单。登记结果记在 supply_sync_cursor（job = webhook-register）。
 */
@Component
public class WebhookHealthChecker {

    private static final Logger log = LoggerFactory.getLogger(WebhookHealthChecker.class);

    static final String JOB = "webhook-register";
    static final String STALE = "WEBHOOK_STALE";

    private final SupplierRepository suppliers;
    private final InboxRepository inbox;
    private final SupplierCalls calls;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final String baseUrl;

    public WebhookHealthChecker(
            SupplierRepository suppliers,
            InboxRepository inbox,
            SupplierCalls calls,
            SupplyExceptions exceptions,
            SupplySettings settings,
            IdGenerator ids,
            Clock clock,
            PlatformTransactionManager txm,
            @Value("${shop.supply.webhook-base-url:}") String baseUrl) {
        this.suppliers = suppliers;
        this.inbox = inbox;
        this.calls = calls;
        this.exceptions = exceptions;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
    }

    /** @return 重新登记（或尝试登记）的连接数 */
    public int runDue() {
        if (!settings.enabled()) {
            return 0;
        }
        Instant now = clock.instant();
        Duration staleAfter = settings.webhookStaleAfter();
        int n = 0;
        for (SupplierRow s : suppliers.listSuppliers()) {
            for (var c : suppliers.listConnections(s.id())) {
                if (!"ACTIVE".equals(c.status())) {
                    continue;
                }
                SupplyProfile profile;
                try {
                    profile = calls.profile(s.providerCode(), c.connectionId());
                } catch (SpiException e) {
                    continue;
                }
                if (profile.pushTopics().isEmpty()) {
                    continue;
                }
                Map<String, Instant> seen = inbox.lastSeen(c.connectionId()).stream()
                        .collect(Collectors.toMap(
                                InboxRepository.TopicSeen::topic, InboxRepository.TopicSeen::lastReceivedAt));
                Instant since = suppliers.lastSuccess(c.connectionId(), JOB).orElse(null);
                Set<EventTopic> stale = EnumSet.noneOf(EventTopic.class);
                for (EventTopic t : profile.pushTopics()) {
                    Instant last = seen.get(t.name());
                    if (last == null) {
                        last = since;
                    }
                    if (last == null || !last.plus(staleAfter).isAfter(now)) {
                        stale.add(t);
                    }
                }
                if (stale.isEmpty()) {
                    continue;
                }
                n++;
                register(s, c.connectionId(), profile.pushTopics(), stale, now);
            }
        }
        return n;
    }

    private void register(
            SupplierRow s, String connectionId, Set<EventTopic> topics, Set<EventTopic> stale, Instant now) {
        String detail = "stale topics " + stale;
        if (!baseUrl.isEmpty()) {
            URI callback = URI.create(baseUrl + "/webhooks/supply/" + s.providerCode() + "/" + connectionId);
            try {
                calls.call(s.providerCode(), connectionId, null, (p, ctx) -> {
                    p.webhooks()
                            .orElseThrow(() -> SpiException.unsupported("webhooks"))
                            .register(ctx, callback, topics);
                    return null;
                });
                detail += ", re-registered";
            } catch (SpiException e) {
                detail += ", register failed " + e.kind();
            }
        } else {
            detail += ", shop.supply.webhook-base-url not configured";
        }
        log.warn("supply webhook stale on {}: {}", connectionId, detail);
        String d = detail;
        tx.executeWithoutResult(st -> {
            suppliers.markSuccess(ids.nextId(), s.id(), connectionId, JOB, null, now);
            exceptions.open(s.id(), STALE, SupplyExceptions.REF_CONNECTION, connectionId, "WEBHOOK_STALE", d);
        });
    }
}
