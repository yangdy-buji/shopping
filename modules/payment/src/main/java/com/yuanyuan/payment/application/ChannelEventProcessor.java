package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.channel.payment.api.StandardEventType;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.channel.payment.ChannelPaymentEvent;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.ChannelEventRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 渠道事件消费（支付“webhook 处理”第 2–3 步）：ChannelPaymentEvent（webhook）与 listEvents 补拉走同一入口，先按 (provider, event_id)
 * 写 channel_event 去重（重放直接忽略），再推进状态机；处理失败（如事件先于本地记录渠道单号到达）置 FAILED，由重试任务再处理。
 * 拒付与早期欺诈预警交给 {@link DisputeProcessor}（迭代 4）；卡信息更新仍记 IGNORED。
 */
@Component
class ChannelEventProcessor {

    private static final Logger log = LoggerFactory.getLogger(ChannelEventProcessor.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** FAILED 事件的最大重试次数，超过后留待人工处理。 */
    static final int MAX_RETRY = 10;

    private final PaySupport s;
    private final ChannelEventMapper events;
    private final PayTransactionMapper txns;
    private final RefundMapper refunds;
    private final PaymentResultProcessor results;
    private final RefundEngine refundEngine;
    private final DisputeProcessor disputes;

    ChannelEventProcessor(
            PaySupport s,
            ChannelEventMapper events,
            PayTransactionMapper txns,
            RefundMapper refunds,
            PaymentResultProcessor results,
            RefundEngine refundEngine,
            DisputeProcessor disputes) {
        this.disputes = disputes;
        this.s = s;
        this.events = events;
        this.txns = txns;
        this.refunds = refunds;
        this.results = results;
        this.refundEngine = refundEngine;
    }

    /** 标准化渠道事件（webhook 事件与补拉结果的公共形态）。 */
    record Data(
            String provider,
            String eventId,
            String type,
            String rawType,
            String channelPaymentId,
            String channelChargeId,
            String channelRefundId,
            String balanceTxnId,
            Money amount,
            String failCode,
            String failReason,
            String channelDisputeId,
            String disputeStatus,
            String disputeReason,
            Instant evidenceDueBy,
            String warningId,
            String fraudType,
            List<Funds> funds) {

        /** 拒付余额交易：amount 负 = 扣款、正 = 返还；fee 正 = 平台付出、负 = 退回。 */
        record Funds(String balanceTxnId, Money amount, Money fee) {}

        /** 迭代 2 口径（无拒付字段），测试与支付类事件用。 */
        Data(
                String provider,
                String eventId,
                String type,
                String rawType,
                String channelPaymentId,
                String channelChargeId,
                String channelRefundId,
                String balanceTxnId,
                Money amount,
                String failCode,
                String failReason) {
            this(
                    provider,
                    eventId,
                    type,
                    rawType,
                    channelPaymentId,
                    channelChargeId,
                    channelRefundId,
                    balanceTxnId,
                    amount,
                    failCode,
                    failReason,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    List.of());
        }

        static Data of(ChannelPaymentEvent e) {
            return new Data(
                    e.provider(),
                    e.channelEventId(),
                    e.type(),
                    e.rawType(),
                    e.channelPaymentId(),
                    e.channelChargeId(),
                    e.channelRefundId(),
                    e.balanceTxnId(),
                    e.amount(),
                    e.channelFailCode(),
                    e.failReason(),
                    e.channelDisputeId(),
                    e.disputeStatus(),
                    e.disputeReason(),
                    e.evidenceDueBy(),
                    e.warningId(),
                    e.fraudType(),
                    e.disputeFunds() == null
                            ? List.of()
                            : e.disputeFunds().stream()
                                    .map(f -> new Funds(f.balanceTxnId(), f.amount(), f.fee()))
                                    .toList());
        }

        static Data of(ChannelEventView e) {
            return new Data(
                    e.provider(),
                    e.eventId(),
                    e.type().name(),
                    e.rawType(),
                    e.channelPaymentId(),
                    e.channelChargeId(),
                    e.channelRefundId(),
                    e.balanceTxnId(),
                    e.amount(),
                    e.channelFailCode(),
                    e.failReason() == null ? null : e.failReason().name(),
                    e.channelDisputeId(),
                    e.disputeStatus(),
                    e.disputeReason(),
                    e.evidenceDueBy(),
                    e.warningId(),
                    e.fraudType(),
                    e.disputeFunds() == null
                            ? List.of()
                            : e.disputeFunds().stream()
                                    .map(f -> new Funds(f.balanceTxnId(), f.amount(), f.fee()))
                                    .toList());
        }

        Map<String, String> toMap() {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("provider", provider);
            m.put("eventId", eventId);
            m.put("type", type);
            m.put("rawType", rawType);
            m.put("channelPaymentId", channelPaymentId);
            m.put("channelChargeId", channelChargeId);
            m.put("channelRefundId", channelRefundId);
            m.put("balanceTxnId", balanceTxnId);
            m.put("amount", amount == null ? null : amount.toPlainString());
            m.put("currency", amount == null ? null : amount.currency().getCurrencyCode());
            m.put("failCode", failCode);
            m.put("failReason", failReason);
            m.put("channelDisputeId", channelDisputeId);
            m.put("disputeStatus", disputeStatus);
            m.put("disputeReason", disputeReason);
            m.put("evidenceDueBy", evidenceDueBy == null ? null : evidenceDueBy.toString());
            m.put("warningId", warningId);
            m.put("fraudType", fraudType);
            if (funds != null && !funds.isEmpty()) {
                List<Map<String, String>> fs = funds.stream()
                        .map(f -> {
                            Map<String, String> x = new LinkedHashMap<>();
                            x.put("balanceTxnId", f.balanceTxnId());
                            x.put("amount", f.amount().toPlainString());
                            x.put("fee", f.fee() == null ? "0" : f.fee().toPlainString());
                            x.put("currency", f.amount().currency().getCurrencyCode());
                            return x;
                        })
                        .toList();
                m.put("disputeFunds", JSON.writeValueAsString(fs));
            }
            return m;
        }

        static Data fromMap(Map<String, String> m) {
            Money amount = m.get("amount") == null
                    ? null
                    : PaymentMappings.money(new BigDecimal(m.get("amount")), m.get("currency"));
            return new Data(
                    m.get("provider"),
                    m.get("eventId"),
                    m.get("type"),
                    m.get("rawType"),
                    m.get("channelPaymentId"),
                    m.get("channelChargeId"),
                    m.get("channelRefundId"),
                    m.get("balanceTxnId"),
                    amount,
                    m.get("failCode"),
                    m.get("failReason"),
                    m.get("channelDisputeId"),
                    m.get("disputeStatus"),
                    m.get("disputeReason"),
                    m.get("evidenceDueBy") == null ? null : Instant.parse(m.get("evidenceDueBy")),
                    m.get("warningId"),
                    m.get("fraudType"),
                    m.get("disputeFunds") == null
                            ? List.of()
                            : JSON
                                    .readValue(m.get("disputeFunds"), new TypeReference<List<Map<String, String>>>() {})
                                    .stream()
                                    .map(x -> new Funds(
                                            x.get("balanceTxnId"),
                                            PaymentMappings.money(new BigDecimal(x.get("amount")), x.get("currency")),
                                            PaymentMappings.money(new BigDecimal(x.get("fee")), x.get("currency"))))
                                    .toList());
        }
    }

    /**
     * 不开外层事务（NOT_SUPPORTED）：各步骤自己开 REQUIRES_NEW 事务，事务提交后的渠道调用（如关单后到账退款）不会占着监听器的数据库连接；
     * 事件发布登记的完成标记不依赖监听器事务。
     */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ChannelPaymentEvent event) {
        process(Data.of(event));
    }

    /** @return false 表示重复事件（已处理过） */
    boolean process(Data d) {
        ChannelEventRow row = new ChannelEventRow();
        row.id = s.ids.nextId();
        row.provider = d.provider();
        row.eventId = d.eventId();
        row.eventType = d.type();
        row.rawType = d.rawType() == null ? d.type() : d.rawType();
        row.payload = JSON.writeValueAsString(d.toMap());
        row.receivedAt = s.nowUtc();
        Integer n = s.tx(st -> events.insertIgnore(row));
        if (n == null || n == 0) {
            log.debug("channel event duplicate: {} {}", d.provider(), d.eventId());
            return false;
        }
        handleAndMark(row.id, d, 0);
        return true;
    }

    /**
     * 重试 FAILED 与遗留的 PENDING。逐条容错：负载无法解析的事件置 FAILED 并累加重试次数（达到上限后退出重试队列），
     * 任一条出错都不中断本批（查询按 id 排序，一条“毒丸”中断整批会让后面的事件永远得不到重试）。
     */
    int retry(int limit) {
        List<ChannelEventRow> rows = events.findRetryable(MAX_RETRY, s.nowUtc().minusMinutes(5), limit);
        for (ChannelEventRow r : rows) {
            try {
                Data d;
                try {
                    d = Data.fromMap(JSON.readValue(r.payload, new TypeReference<Map<String, String>>() {}));
                } catch (RuntimeException e) {
                    log.error("channel event {} payload unreadable, marked FAILED", r.eventId, e);
                    s.tx(x -> events.markProcessed(
                            r.id, ProcessStatus.FAILED.name(), "payload unreadable", 1, s.nowUtc()));
                    continue;
                }
                handleAndMark(r.id, d, 1);
            } catch (RuntimeException e) {
                log.error("channel event {} retry failed unexpectedly", r.eventId, e);
            }
        }
        return rows.size();
    }

    private void handleAndMark(long id, Data d, int retryInc) {
        Result r;
        try {
            r = handle(d);
        } catch (RuntimeException e) {
            log.warn("channel event {} processing failed: {}", d.eventId(), e.toString());
            r = new Result(ProcessStatus.FAILED, e.getClass().getSimpleName());
        }
        Result result = r;
        // 首次处理失败也计一次重试，保证 FAILED 的事件最多重试 MAX_RETRY 次
        int inc = result.status() == ProcessStatus.FAILED ? Math.max(retryInc, 1) : retryInc;
        s.tx(x -> events.markProcessed(id, result.status().name(), result.note(), inc, s.nowUtc()));
    }

    /** channel_event.process_status（库中存名称；PENDING 为入库初始值，由 SQL 写入）。 */
    enum ProcessStatus {
        /** 已推进状态机（含拒付记录、预警）。 */
        DONE,
        /** 处理失败（如事件先于本地记录渠道单号到达），由重试任务再处理。 */
        FAILED,
        /** 不需要处理：未知类型、乱序或重复导致的状态迁移不允许。 */
        IGNORED,
        /** 渠道实收与尝试金额不一致：不推进、不重试，告警人工核对。 */
        AMOUNT_MISMATCH
    }

    record Result(ProcessStatus status, String note) {

        static Result txnNotFound() {
            return new Result(ProcessStatus.FAILED, "txn not found");
        }
    }

    /** 事件类型按标准类型名解析；未知名称（如旧版本写入的类型）返回空，按 IGNORED 记录而不是抛异常。 */
    static StandardEventType typeOf(String type) {
        if (type == null) {
            return null;
        }
        try {
            return StandardEventType.valueOf(type);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Result handle(Data d) {
        StandardEventType type = typeOf(d.type());
        if (type == null) {
            return new Result(ProcessStatus.IGNORED, "not handled");
        }
        return switch (type) {
            case PAYMENT_SUCCEEDED, PAYMENT_FAILED, PAYMENT_PROCESSING, PAYMENT_CANCELED -> payment(d, type);
            case REFUND_SUCCEEDED, REFUND_FAILED -> refund(d, type);
            case DISPUTE_OPENED, DISPUTE_UPDATED, DISPUTE_FUNDS_WITHDRAWN, DISPUTE_FUNDS_REINSTATED, DISPUTE_CLOSED ->
                dispute(disputes.onDispute(d));
            case EARLY_FRAUD_WARNING -> dispute(disputes.onEarlyFraudWarning(d));
            case REFUND_UPDATED, PAYMENT_METHOD_UPDATED -> new Result(ProcessStatus.IGNORED, "not handled");
        };
    }

    /** 支付尝试事件：按渠道支付单号找本地尝试，交给唯一的状态推进入口 {@link PaymentResultProcessor}。 */
    private Result payment(Data d, StandardEventType type) {
        PayTransactionRow t =
                d.channelPaymentId() == null ? null : txns.findByChannelPayment(d.provider(), d.channelPaymentId());
        if (t == null) {
            return Result.txnNotFound();
        }
        PaymentResultProcessor.Outcome o = switch (type) {
            case PAYMENT_SUCCEEDED -> results.succeed(t.txnNo, d.amount(), d.channelChargeId(), d.balanceTxnId());
            case PAYMENT_FAILED -> results.fail(t.txnNo, PaymentMappings.failReason(d.failReason()), d.failCode());
            case PAYMENT_PROCESSING -> results.processing(t.txnNo);
            default -> results.cancel(t.txnNo);
        };
        if (type == StandardEventType.PAYMENT_FAILED && o != PaymentResultProcessor.Outcome.NOT_FOUND) {
            // 失败扣款的卡校验结果（有就存，变更 iteration-5 #805）；同步确认已记失败（IGNORED）时也补记
            results.recordFailedCardChecks(t.txnNo);
        }
        return switch (o) {
            case AMOUNT_MISMATCH -> new Result(ProcessStatus.AMOUNT_MISMATCH, "channel amount != txn amount");
            case NOT_FOUND -> Result.txnNotFound();
            case IGNORED, ALREADY -> new Result(ProcessStatus.IGNORED, "transition not allowed: " + t.status);
            default -> new Result(ProcessStatus.DONE, o.name());
        };
    }

    /** 退款事件：按渠道退款号找退款尝试（渠道同步返回前 webhook 先到时找不到，置 FAILED 待重试）。 */
    private Result refund(Data d, StandardEventType type) {
        RefundAttemptRow a =
                d.channelRefundId() == null ? null : refunds.findAttemptByChannelRefund(d.channelRefundId());
        if (a == null) {
            return new Result(ProcessStatus.FAILED, "refund attempt not found");
        }
        refundEngine.apply(
                a.attemptNo,
                d.channelRefundId(),
                type == StandardEventType.REFUND_SUCCEEDED ? RefundChannelStatus.SUCCEEDED : RefundChannelStatus.FAILED,
                d.failCode());
        return new Result(ProcessStatus.DONE, null);
    }

    private static Result dispute(DisputeProcessor.Outcome o) {
        return o == DisputeProcessor.Outcome.TXN_NOT_FOUND
                ? Result.txnNotFound()
                : new Result(ProcessStatus.DONE, o.name());
    }
}
