package com.yuanyuan.invoice.application;

import com.yuanyuan.channel.tax.api.InvoiceChannelApi;
import com.yuanyuan.channel.tax.api.InvoiceChannelApi.Lookup;
import com.yuanyuan.channel.tax.api.InvoiceChannelApi.Submission;
import com.yuanyuan.common.Money;
import com.yuanyuan.invoice.domain.InvoicePlan;
import com.yuanyuan.invoice.infrastructure.InvoiceRecordMapper;
import com.yuanyuan.invoice.infrastructure.InvoiceRecordRow;
import com.yuanyuan.invoice.infrastructure.InvoiceRequestMapper;
import com.yuanyuan.invoice.infrastructure.InvoiceRequestRow;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

/**
 * 开票记录推进（定时任务 {@code invoice.issue}，cn-#39）：SUBMITTING 的记录向服务商提交，PROCESSING 的按请求号查询。
 *
 * <p>先占住（租约 + version），在事务外调服务商，再在申请行锁内记结果；记录结束（开具 / 失败）后申请再对账。同一请求号重复提交不会重复开具
 * （服务商幂等），结果未知（超时）时先查后提。
 */
@Component
public class InvoiceProcessor {

    private static final Logger log = LoggerFactory.getLogger(InvoiceProcessor.class);

    /** 查询超时（多次查询仍在开具中）的原因码；后台重试时继续查询、不换号。 */
    static final String TIMEOUT = "TIMEOUT";
    /** 提交重试用完。 */
    static final String RETRY_EXHAUSTED = "RETRY_EXHAUSTED";

    /** 结果不明的失败（服务商可能已受理）：重试只能用原请求号，不能换号重开。 */
    static boolean ambiguous(String reasonCode) {
        return TIMEOUT.equals(reasonCode) || RETRY_EXHAUSTED.equals(reasonCode);
    }

    /** 提交失败（可重试）后的等待；用完记 FAILED。 */
    static final List<Duration> SUBMIT_BACKOFF = List.of(
            Duration.ofMinutes(1),
            Duration.ofMinutes(5),
            Duration.ofMinutes(30),
            Duration.ofHours(2),
            Duration.ofHours(6),
            Duration.ofHours(12),
            Duration.ofHours(24));
    /**
     * “提交结果未知 + 服务商查无”后重提前的等待：与可重试失败用同一张退避表，按已提交次数取；次数用完返回 null（记失败转人工）。
     *
     * @param attempts 已提交次数（≥ 1）
     */
    static Duration resubmitDelay(int attempts) {
        return attempts > SUBMIT_BACKOFF.size() ? null : SUBMIT_BACKOFF.get(Math.max(attempts, 1) - 1);
    }

    /** 第 n 次查询后的等待；之后每小时一次，共 {@link #MAX_POLLS} 次（约 2 天）后记 FAILED（TIMEOUT）。 */
    static final List<Duration> POLL_BACKOFF = List.of(
            Duration.ofSeconds(30),
            Duration.ofMinutes(1),
            Duration.ofMinutes(2),
            Duration.ofMinutes(5),
            Duration.ofMinutes(10),
            Duration.ofMinutes(30));

    static final int MAX_POLLS = 54;
    static final Duration FIRST_POLL = Duration.ofSeconds(30);
    /** 调用服务商的租约（开票提交超时 40 秒）。 */
    static final Duration LEASE = Duration.ofMinutes(5);

    private final InvoiceRequestMapper requests;
    private final InvoiceRecordMapper records;
    private final InvoiceChannelApi channel;
    private final InvoiceService service;
    private final TransactionTemplate tx;

    InvoiceProcessor(
            InvoiceRequestMapper requests,
            InvoiceRecordMapper records,
            InvoiceChannelApi channel,
            InvoiceService service,
            TransactionTemplate tx) {
        this.requests = requests;
        this.records = records;
        this.channel = channel;
        this.service = service;
        this.tx = tx;
    }

    /** 处理到期的记录，返回处理条数（定时任务入口；集成测试直接调用）。 */
    public int processDue() {
        int n = 0;
        for (InvoiceRecordRow r : records.due(service.now(), 50)) {
            try {
                if (process(r)) {
                    n++;
                }
            } catch (RuntimeException e) {
                log.warn(
                        "invoice record processing error: record={}, {}",
                        r.recordNo,
                        e.getClass().getSimpleName());
            }
        }
        return n;
    }

    boolean process(InvoiceRecordRow r) {
        LocalDateTime claimedAt = service.now();
        if (records.claim(r.recordNo, r.status, r.version, claimedAt.plus(LEASE), claimedAt) == 0) {
            return false;
        }
        int claimedVersion = r.version + 1;
        if ("SUBMITTING".equals(r.status)) {
            Submission s = submit(r);
            tx.executeWithoutResult(st -> applySubmission(r.recordNo, claimedVersion, s));
        } else {
            Lookup l = query(r);
            tx.executeWithoutResult(st -> applyLookup(r.recordNo, claimedVersion, l));
        }
        return true;
    }

    // ---------------------------------------------------------------- 调服务商（事务外）

    private Submission submit(InvoiceRecordRow r) {
        try {
            if (r.blue()) {
                InvoiceRequestRow q = requests.findByOrder(r.orderNo);
                Currency cur = Currency.getInstance(r.currency);
                List<InvoicePlan.Line> lines =
                        InvoiceService.JSON.readValue(r.linesJson, new TypeReference<List<InvoicePlan.Line>>() {});
                return channel.issue(new InvoiceChannelApi.IssueInvoiceCommand(
                        r.recordNo,
                        Boolean.TRUE.equals(r.special),
                        new InvoiceChannelApi.Title(
                                q.company(),
                                q.titleName,
                                q.taxNo,
                                q.address,
                                q.phone,
                                q.bankName,
                                q.bankAccount,
                                q.mobile,
                                q.email),
                        lines.stream()
                                .map(l -> new InvoiceChannelApi.Line(
                                        l.name(),
                                        l.taxCode(),
                                        null,
                                        null,
                                        l.quantity(),
                                        Money.of(l.amount(), cur),
                                        l.taxRate(),
                                        Money.of(l.taxAmount(), cur)))
                                .toList(),
                        "订单 " + r.orderNo,
                        r.createdAt.toInstant(ZoneOffset.UTC)));
            }
            InvoiceRecordRow blue = records.find(r.originalRecordNo);
            return channel.red(new InvoiceChannelApi.RedInvoiceCommand(
                    r.recordNo, blue.recordNo, blue.invoiceNo, r.redReason, r.createdAt.toInstant(ZoneOffset.UTC)));
        } catch (RuntimeException e) {
            log.warn(
                    "invoice submit error: record={}, {}",
                    r.recordNo,
                    e.getClass().getSimpleName());
            return new Submission(
                    Submission.Result.RETRY, null, "ERROR", e.getClass().getSimpleName());
        }
    }

    private Lookup query(InvoiceRecordRow r) {
        try {
            return channel.query(r.recordNo);
        } catch (RuntimeException e) {
            log.warn(
                    "invoice query error: record={}, {}",
                    r.recordNo,
                    e.getClass().getSimpleName());
            return new Lookup(Lookup.Found.RETRY, null);
        }
    }

    // ---------------------------------------------------------------- 记结果（申请行锁内）

    private void applySubmission(String recordNo, int version, Submission s) {
        InvoiceRecordRow head = records.find(recordNo);
        InvoiceRequestRow q = requests.lockByOrder(head.orderNo);
        InvoiceRecordRow r = records.find(recordNo);
        if (r.version != version || !"SUBMITTING".equals(r.status)) {
            log.info("invoice record changed concurrently: {}", recordNo);
            return;
        }
        LocalDateTime now = service.now();
        r.attempts = r.attempts + 1;
        r.updatedAt = now;
        switch (s.result()) {
            case ACCEPTED, UNKNOWN -> {
                // 未知（超时）也转查询：查无再按同一请求号重提
                r.status = "PROCESSING";
                r.providerSerialNo = s.providerSerialNo() != null ? s.providerSerialNo() : r.providerSerialNo;
                r.polls = 0;
                r.nextRetryAt = now.plus(FIRST_POLL);
                r.reasonCode = s.result() == Submission.Result.UNKNOWN ? "UNKNOWN" : null;
            }
            case RETRY -> {
                if (r.attempts <= SUBMIT_BACKOFF.size()) {
                    r.nextRetryAt = now.plus(SUBMIT_BACKOFF.get(r.attempts - 1));
                    r.reasonCode = s.reasonCode();
                    r.detail = detail(s.detail());
                } else {
                    fail(r, RETRY_EXHAUSTED, s.detail());
                }
            }
            case UNSUPPORTED -> {
                if (!r.blue()) {
                    // 服务商换成了不支持红冲的：转人工
                    r.status = "RED_MANUAL";
                    r.nextRetryAt = null;
                    r.reasonCode = "UNSUPPORTED";
                } else {
                    fail(r, "UNSUPPORTED", s.detail());
                }
            }
            case REJECTED -> fail(r, s.reasonCode() == null ? "REJECTED" : s.reasonCode(), s.detail());
        }
        save(r);
        if ("FAILED".equals(r.status)) {
            log.warn("invoice submit failed: record={}, reason={}", r.recordNo, r.reasonCode);
            service.recordFailed(q, r, now);
        } else if ("RED_MANUAL".equals(r.status)) {
            service.transitionOrFail(q.id, q.version, q.orderNo, "RED_MANUAL", r.recordNo, null, now);
        }
    }

    /**
     * 在申请行锁内落一次开票结果查询：记录版本变了或已不是 PROCESSING 就跳过。
     * 查到 ISSUED 记票号、开具时间与版式文件，蓝票交 blueIssued（发 InvoiceIssued）、红票交 redIssued（发 InvoiceReversed）；
     * 查到 FAILED / VOIDED 记 PROVIDER_FAILED / VOIDED 失败，不支持查询记 UNSUPPORTED 失败，失败都把申请转 FAILED。
     * 查无且没有服务商流水号时转 SUBMITTING 按同一请求号重提（按 SUBMIT_BACKOFF 退避），次数用完记 RETRY_EXHAUSTED 失败。
     * 其余情况退避再查（POLL_BACKOFF，用完后每小时一次），满 MAX_POLLS（54）次记 TIMEOUT 失败。
     */
    private void applyLookup(String recordNo, int version, Lookup l) {
        InvoiceRecordRow head = records.find(recordNo);
        InvoiceRequestRow q = requests.lockByOrder(head.orderNo);
        InvoiceRecordRow r = records.find(recordNo);
        if (r.version != version || !"PROCESSING".equals(r.status)) {
            log.info("invoice record changed concurrently: {}", recordNo);
            return;
        }
        LocalDateTime now = service.now();
        r.updatedAt = now;
        InvoiceChannelApi.InvoiceView v = l.invoice();
        if (l.found() == Lookup.Found.FOUND && "ISSUED".equals(v.status())) {
            r.status = "ISSUED";
            r.invoiceNo = v.invoiceNo();
            r.issuedAt = v.issuedAt() == null ? now : LocalDateTime.ofInstant(v.issuedAt(), ZoneOffset.UTC);
            r.pdfUrl = v.pdfUrl();
            r.ofdUrl = v.ofdUrl();
            r.providerSerialNo = v.providerSerialNo() != null ? v.providerSerialNo() : r.providerSerialNo;
            r.reasonCode = null;
            r.detail = null;
            r.nextRetryAt = null;
            if (v.total() != null && v.total().amount().compareTo(r.amount.abs()) != 0 && r.blue()) {
                log.warn("invoice amount differs from provider: record={}", r.recordNo);
            }
            save(r);
            if (r.blue()) {
                service.blueIssued(q, r, now);
            } else {
                service.redIssued(q, r, false, now);
            }
            return;
        }
        if (l.found() == Lookup.Found.FOUND && ("FAILED".equals(v.status()) || "VOIDED".equals(v.status()))) {
            fail(r, "FAILED".equals(v.status()) ? "PROVIDER_FAILED" : "VOIDED", v.failReason());
            save(r);
            log.warn("invoice failed at provider: record={}", r.recordNo);
            service.recordFailed(q, r, now);
            return;
        }
        if (l.found() == Lookup.Found.NOT_FOUND && r.providerSerialNo == null) {
            // 提交结果未知且服务商查无：按同一请求号重提。重提也受提交次数上限与退避约束（变更 iteration-5 #826）：
            // 服务商持续超时时“提交超时 → 查无 → 立即重提”会无限循环、每 30 秒打一次服务商；到上限记失败转人工清单
            Duration wait = resubmitDelay(r.attempts);
            if (wait == null) {
                fail(r, RETRY_EXHAUSTED, null);
                save(r);
                log.warn("invoice submit still unknown after {} attempts: record={}", r.attempts, r.recordNo);
                service.recordFailed(q, r, now);
                return;
            }
            r.status = "SUBMITTING";
            r.nextRetryAt = now.plus(wait);
            save(r);
            return;
        }
        if (l.found() == Lookup.Found.UNSUPPORTED) {
            fail(r, "UNSUPPORTED", null);
            save(r);
            service.recordFailed(q, r, now);
            return;
        }
        // 仍在开具中、刚受理查不到、或查询暂时失败：退避再查
        r.polls = r.polls + 1;
        if (r.polls >= MAX_POLLS) {
            fail(r, TIMEOUT, null);
            save(r);
            log.warn("invoice still processing after {} polls: record={}", r.polls, r.recordNo);
            service.recordFailed(q, r, now);
            return;
        }
        r.nextRetryAt = now.plus(r.polls <= POLL_BACKOFF.size() ? POLL_BACKOFF.get(r.polls - 1) : Duration.ofHours(1));
        save(r);
    }

    private static void fail(InvoiceRecordRow r, String reason, String detail) {
        r.status = "FAILED";
        r.reasonCode = reason;
        r.detail = detail(detail);
        r.nextRetryAt = null;
        if (!r.blue() && !ambiguous(reason)) {
            // 明确失败的红票不占“一张蓝票一张红票”的唯一键，重试时可再建；结果不明的仍占着（只能原号重试）
            r.redOf = null;
        }
    }

    private void save(InvoiceRecordRow r) {
        if (records.update(r) == 0) {
            throw new IllegalStateException("invoice record changed concurrently: " + r.recordNo);
        }
        r.version = r.version + 1;
    }

    private static String detail(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 255 ? s : s.substring(0, 255);
    }
}
