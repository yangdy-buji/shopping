package com.yuanyuan.payment.application;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.payment.infrastructure.ReconcileMapper;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.BatchRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.DiffRow;
import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 对账差异：登记差异、当日本地多出（LOCAL_ONLY）、到期次日复核（从 {@link ReconcileService} 拆出，iteration-5 #891）。 */
@Component
class ReconcileDiffs {

    private static final Logger log = LoggerFactory.getLogger(ReconcileDiffs.class);

    private final PaySupport s;
    private final ReconcileMapper rec;

    ReconcileDiffs(PaySupport s, ReconcileMapper rec) {
        this.s = s;
        this.rec = rec;
    }

    /** 当日写入、仍未对平的本地渠道流水：我方有渠道无，先待次日复核（跨日时点差）。 */
    void localOnly(BatchRow batch, ReconcileService.Tally tally) {
        LocalDateTime from = batch.settleDate.atStartOfDay();
        LocalDateTime to = batch.settleDate.plusDays(1).atStartOfDay();
        for (PayFlowRow f : rec.unreconciledFlows(batch.provider, from, to)) {
            diff(
                    batch,
                    f.channelRef,
                    f.balanceTxnId,
                    f.type,
                    "LOCAL_ONLY",
                    null,
                    f.amount,
                    f.flowNo,
                    f.currency,
                    "PENDING_NEXT_DAY",
                    null,
                    tally);
        }
    }

    /** 到期复核：已对平 → RESOLVED（MATCHED_NEXT_DAY），否则转 OPEN 进待办。 */
    void recheck(String provider, LocalDate day) {
        for (DiffRow d : rec.dueRechecks(provider, day)) {
            boolean ok = settled(d);
            LocalDateTime now = s.nowUtc();
            s.tx(st -> rec.settleRecheck(
                    d.id,
                    ok ? "RESOLVED" : "OPEN",
                    ok ? ReconcileService.MATCHED_NEXT_DAY : d.note,
                    ok ? null : now.plus(ReconcileService.DUE),
                    ok ? now : null,
                    now));
        }
    }

    private boolean settled(DiffRow d) {
        if ("LOCAL_ONLY".equals(d.diffType)) {
            PayFlowRow f = d.channelRef == null ? null : rec.findFlow(d.provider, d.channelRef, d.flowType);
            return f != null && Boolean.TRUE.equals(f.reconciled);
        }
        PayFlowRow f = d.channelRef == null ? null : rec.findFlow(d.provider, d.channelRef, d.flowType);
        if (f == null || d.channelAmount == null || f.amount.compareTo(d.channelAmount) != 0) {
            return false;
        }
        s.tx(st -> rec.markReconciled(f.flowNo));
        return true;
    }

    void diff(
            BatchRow batch,
            String channelRef,
            String balanceTxnId,
            String flowType,
            String diffType,
            BigDecimal channelAmount,
            BigDecimal localAmount,
            String flowNo,
            String currency,
            String status,
            String note,
            ReconcileService.Tally tally) {
        DiffRow d = new DiffRow();
        d.id = s.ids.nextId();
        d.provider = batch.provider;
        d.batchId = batch.id;
        d.bizDate = batch.settleDate;
        d.diffType = diffType;
        d.flowType = flowType;
        d.channelRef = channelRef;
        d.balanceTxnId = balanceTxnId;
        d.flowNo = flowNo;
        d.channelAmount = channelAmount;
        d.localAmount = localAmount;
        d.currency = currency == null ? SiteContext.currencyCode() : currency;
        d.status = status;
        d.note = note == null ? null : note.length() > 255 ? note.substring(0, 255) : note;
        d.createdAt = s.nowUtc();
        if ("PENDING_NEXT_DAY".equals(status)) {
            d.recheckOn = batch.settleDate.plusDays(1);
        } else if ("OPEN".equals(status)) {
            d.dueAt = d.createdAt.plus(ReconcileService.DUE);
        } else if ("AUTO_FIXED".equals(status)) {
            d.resolvedAt = d.createdAt;
        }
        if (s.tx(st -> rec.insertDiffIgnore(d)) > 0) {
            if ("AUTO_FIXED".equals(status)) {
                tally.autos++;
            } else {
                tally.diffs++;
            }
            if ("OPEN".equals(status)) {
                log.warn("reconcile diff {} {} {} ref={}", batch.settleDate, diffType, flowType, channelRef);
            }
        }
    }
}
