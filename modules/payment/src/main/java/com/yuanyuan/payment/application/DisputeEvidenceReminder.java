package com.yuanyuan.payment.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.payment.DisputeEvidenceDue;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.DisputeMapper;
import com.yuanyuan.payment.infrastructure.DisputeMapper.DisputeRow;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 举证截止前 3 天提醒（支付“拒付”与定时任务清单中的 DisputeEvidenceJob；变更 iteration-4 #132）。设计原为“截止前 3 天由 EvidenceAssembler 生成证据草稿”，
 * 但汇总需要读交易、履约、客服数据而支付只依赖 config 与 channel-payment：草稿改由管理后台“生成证据草稿”在 web-admin 聚合（变更 #134，
 * 参考 Shopify 自动附订单与物流证据），本任务只对截止前 3 天内仍未提交证据的拒付发一次 {@link DisputeEvidenceDue}（通知运营），
 * 逐条独立事务：先条件更新 evidence_reminded_at 再发事件，并发或重跑只发一次。
 */
@Component
class DisputeEvidenceReminder {

    private static final Logger log = LoggerFactory.getLogger(DisputeEvidenceReminder.class);
    static final Duration LEAD = Duration.ofDays(3);

    private final PaySupport s;
    private final DisputeMapper disputes;
    private final PayOrderMapper orders;

    DisputeEvidenceReminder(PaySupport s, DisputeMapper disputes, PayOrderMapper orders) {
        this.s = s;
        this.disputes = disputes;
        this.orders = orders;
    }

    /** @return 本次发出的提醒数 */
    int remind() {
        LocalDateTime now = s.nowUtc();
        List<DisputeRow> due = disputes.dueForReminder(now, now.plus(LEAD), 200);
        int sent = 0;
        for (DisputeRow r : due) {
            Boolean done = s.tx(st -> {
                if (disputes.markReminded(r.disputeNo, s.nowUtc()) == 0) {
                    return false;
                }
                s.publisher.publishEvent(new DisputeEvidenceDue(
                        DomainEvent.newEventId(),
                        r.disputeNo,
                        s.now(),
                        r.disputeNo,
                        r.parentOrderNo,
                        PaymentMappings.money(r.amount, r.currency),
                        r.reason,
                        PaymentMappings.instant(r.evidenceDueBy),
                        draftReady(r.evidenceDraft),
                        DisputeProcessor.bizCode(orders.findByPayNo(r.payNo))));
                return true;
            });
            if (Boolean.TRUE.equals(done)) {
                sent++;
                log.warn("dispute evidence due soon: dispute={} dueBy={}", r.disputeNo, r.evidenceDueBy);
            }
        }
        return sent;
    }

    static boolean draftReady(String draft) {
        return draft != null && !draft.isBlank() && !"{}".equals(draft.trim());
    }
}
