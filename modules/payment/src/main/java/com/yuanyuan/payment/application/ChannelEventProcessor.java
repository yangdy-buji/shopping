package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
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
            java.time.Instant evidenceDueBy,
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
                    m.get("evidenceDueBy") == null ? null : java.time.Instant.parse(m.get("evidenceDueBy")),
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
                    s.tx(x -> events.markProcessed(r.id, "FAILED", "payload unreadable", 1, s.nowUtc()));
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
        String status;
        String note = null;
        try {
            Result r = handle(d);
            status = r.status();
            note = r.note();
        } catch (RuntimeException e) {
            log.warn("channel event {} processing failed: {}", d.eventId(), e.toString());
            status = "FAILED";
            note = e.getClass().getSimpleName();
        }
        String st = status;
        String nt = note;
        int inc = "FAILED".equals(status) ? Math.max(retryInc, 1) : retryInc;
        s.tx(x -> events.markProcessed(id, st, nt, inc, s.nowUtc()));
    }

    record Result(String status, String note) {}

    private Result handle(Data d) {
        switch (d.type()) {
            case "PAYMENT_SUCCEEDED", "PAYMENT_FAILED", "PAYMENT_PROCESSING", "PAYMENT_CANCELED" -> {
                PayTransactionRow t = d.channelPaymentId() == null
                        ? null
                        : txns.findByChannelPayment(d.provider(), d.channelPaymentId());
                if (t == null) {
                    return new Result("FAILED", "txn not found");
                }
                PaymentResultProcessor.Outcome o = switch (d.type()) {
                    case "PAYMENT_SUCCEEDED" ->
                        results.succeed(t.txnNo, d.amount(), d.channelChargeId(), d.balanceTxnId());
                    case "PAYMENT_FAILED" ->
                        results.fail(t.txnNo, PaymentMappings.failReason(d.failReason()), d.failCode());
                    case "PAYMENT_PROCESSING" -> results.processing(t.txnNo);
                    default -> results.cancel(t.txnNo);
                };
                return switch (o) {
                    case AMOUNT_MISMATCH -> new Result("AMOUNT_MISMATCH", "channel amount != txn amount");
                    case NOT_FOUND -> new Result("FAILED", "txn not found");
                    case IGNORED, ALREADY -> new Result("IGNORED", "transition not allowed: " + t.status);
                    default -> new Result("DONE", o.name());
                };
            }
            case "REFUND_SUCCEEDED", "REFUND_FAILED" -> {
                RefundAttemptRow a =
                        d.channelRefundId() == null ? null : refunds.findAttemptByChannelRefund(d.channelRefundId());
                if (a == null) {
                    return new Result("FAILED", "refund attempt not found");
                }
                refundEngine.apply(
                        a.attemptNo,
                        d.channelRefundId(),
                        "REFUND_SUCCEEDED".equals(d.type())
                                ? RefundChannelStatus.SUCCEEDED
                                : RefundChannelStatus.FAILED,
                        d.failCode());
                return new Result("DONE", null);
            }
            case "DISPUTE_OPENED",
                    "DISPUTE_UPDATED",
                    "DISPUTE_FUNDS_WITHDRAWN",
                    "DISPUTE_FUNDS_REINSTATED",
                    "DISPUTE_CLOSED" -> {
                DisputeProcessor.Outcome o = disputes.onDispute(d);
                return o == DisputeProcessor.Outcome.TXN_NOT_FOUND
                        ? new Result("FAILED", "txn not found")
                        : new Result("DONE", o.name());
            }
            case "EARLY_FRAUD_WARNING" -> {
                DisputeProcessor.Outcome o = disputes.onEarlyFraudWarning(d);
                return o == DisputeProcessor.Outcome.TXN_NOT_FOUND
                        ? new Result("FAILED", "txn not found")
                        : new Result("DONE", o.name());
            }
            default -> {
                return new Result("IGNORED", "not handled");
            }
        }
    }
}
