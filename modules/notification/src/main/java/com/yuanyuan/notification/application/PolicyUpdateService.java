package com.yuanyuan.notification.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.search.CmsPagePublished;
import com.yuanyuan.notification.api.BuyerDirectory;
import com.yuanyuan.notification.api.NotificationBroadcastApi;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.BroadcastMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * POLICY_UPDATE 分批限速告知（通知与统计 §2；变更 iteration-5 #525）。
 * <ul>
 *   <li>重大变更发布时登记一行（事件号唯一），任务每分钟推进一批：游标在本表，买家经 {@link BuyerDirectory} 翻页（通知不依赖用户）；</li>
 *   <li>发布即告知（不等生效），邮件写明生效日（主流电商做法：让买家在生效前看到）；到点的第二次事件 materialChange = false，不再群发；</li>
 *   <li>幂等靠发送日志：requestId = POLICY_UPDATE:{slug}:{version}，任务崩溃重跑、游标没来得及推进都不会多发；</li>
 *   <li>走 sendNow（有重发载荷）：单个地址的临时故障不卡住整批。一批里连续 {@value #STOP_AFTER_PENDING} 封都没结果视为渠道故障，停在这里下一分钟再试，
 *       不把全部买家都写成待重投；</li>
 *   <li>映射停用时不登记；已登记的批次跑到一半被停用，下一轮按结束处理。</li>
 * </ul>
 */
@Service
class PolicyUpdateService implements NotificationBroadcastApi {

    private static final Logger log = LoggerFactory.getLogger(PolicyUpdateService.class);
    static final String TEMPLATE = "POLICY_UPDATE";
    static final String EVENT = "CmsPagePublished";
    static final String BATCH_KEY = "notification.policy-update.batch-per-minute";
    static final int DEFAULT_BATCH = 200;
    static final int MAX_BATCH = 2000;
    static final int STOP_AFTER_PENDING = 5;
    static final String RUNNING = "RUNNING";
    static final String DONE = "DONE";
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US).withZone(SiteContext.businessZone());
    private static final Map<String, String> NAMES = Map.of(
            "returns", "Returns & Refunds Policy",
            "shipping", "Shipping Policy",
            "privacy", "Privacy Policy",
            "notice-at-collection", "Notice at Collection",
            "terms", "Terms of Use",
            "accessibility", "Accessibility Statement",
            "intellectual-property", "Intellectual Property Policy");

    private final BroadcastMapper broadcasts;
    private final BuyerDirectory buyers;
    private final RecipientResolver recipients;
    private final NotificationSendApi send;
    private final com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper mappings;
    private final SysConfig config;
    private final Clock clock;
    private final String buyerBaseUrl;

    PolicyUpdateService(
            BroadcastMapper broadcasts,
            BuyerDirectory buyers,
            RecipientResolver recipients,
            NotificationSendApi send,
            com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper mappings,
            SysConfig config,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.broadcasts = broadcasts;
        this.buyers = buyers;
        this.recipients = recipients;
        this.send = send;
        this.mappings = mappings;
        this.config = config;
        this.clock = clock;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    private boolean enabled() {
        return mappings.templates(EVENT, "BUYER").contains(TEMPLATE);
    }

    /** 事件 → 登记批次（事件号唯一，重投不重复）。 */
    void register(CmsPagePublished e) {
        if (!e.materialChange() || !enabled()) {
            return;
        }
        broadcasts.insertIgnore(new BroadcastMapper.Row(
                e.eventId(), TEMPLATE, e.slug(), e.versionNo(), utc(e.effectiveAt()), RUNNING, now()));
    }

    /** 推进最早的一个批次；每分钟的额度是全局的。 */
    int dispatchBatch() {
        BroadcastMapper.Row b = broadcasts.oldestRunning();
        if (b == null) {
            return 0;
        }
        if (!enabled()) {
            broadcasts.advance(b.id, b.cursorId, 0, 0, DONE, b.version, now());
            log.warn("policy update stopped, mapping disabled: slug={}, version={}", b.slug, b.versionNo);
            return 0;
        }
        int batch = currentBatchSize();
        List<Long> ids = buyers.activeBuyerIdsAfter(b.cursorId, batch);
        if (ids.isEmpty()) {
            broadcasts.advance(b.id, b.cursorId, 0, 0, DONE, b.version, now());
            log.info("policy update finished: slug={}, version={}", b.slug, b.versionNo);
            return 0;
        }
        Map<String, String> vars = variables(b);
        String requestId = TEMPLATE + ":" + b.slug + ":" + b.versionNo;
        long cursor = b.cursorId;
        int sent = 0;
        int failed = 0;
        int pendingInARow = 0;
        for (long id : ids) {
            JobRound.item();
            try {
                var recipient = recipients.resolve(id).orElse(null);
                if (recipient != null) {
                    var r = send.sendNow(new NotificationSendApi.SendNowCommand(
                            requestId, TEMPLATE, "EMAIL", "BUYER", id, recipient.email(), vars));
                    if ("PENDING".equals(r.status())) {
                        pendingInARow++;
                    } else {
                        pendingInARow = 0;
                        if ("SENT".equals(r.status())) {
                            sent++;
                        } else {
                            failed++;
                        }
                    }
                }
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                failed++;
                log.warn(
                        "policy update send failed: recipientId={}, cause={}",
                        id,
                        e.getClass().getSimpleName());
            }
            cursor = id;
            if (pendingInARow >= STOP_AFTER_PENDING) {
                log.warn("policy update paused, channel looks down: slug={}, cursor={}", b.slug, cursor);
                break;
            }
        }
        broadcasts.advance(b.id, cursor, sent, failed, RUNNING, b.version, now());
        return sent;
    }

    int currentBatchSize() {
        return Math.max(1, Math.min(config.getInt(BATCH_KEY, DEFAULT_BATCH), MAX_BATCH));
    }

    private Map<String, String> variables(BroadcastMapper.Row b) {
        Map<String, String> vars = new HashMap<>();
        vars.put("policyName", NAMES.getOrDefault(b.slug, "policies"));
        vars.put("effectiveDate", DATE.format(b.effectiveAt.toInstant(ZoneOffset.UTC)));
        vars.put("policyUrl", buyerBaseUrl + "/policies/" + b.slug);
        return vars;
    }

    @Override
    public List<BroadcastView> listRecent(int limit) {
        return broadcasts.recent(Math.max(1, Math.min(limit, 100))).stream()
                .map(r -> new BroadcastView(
                        String.valueOf(r.id),
                        r.templateCode,
                        r.slug,
                        r.versionNo,
                        r.status,
                        r.sentCount,
                        r.failedCount,
                        instant(r.effectiveAt),
                        instant(r.createdAt),
                        instant(r.updatedAt)))
                .toList();
    }

    private LocalDateTime now() {
        return utc(clock.instant());
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
