package com.yuanyuan.cs.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.cs.api.CsCaseInternalApi.OpenSystemCaseCommand;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.events.trade.PayAmountMismatch;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 到账金额不符转人工（全局 review 决定 2，变更 iteration-5 #821）：开一张 P1 系统工单进待办，由人工核对后补差或退款。
 * 幂等键 PAY_AMOUNT_MISMATCH:支付单号（同一笔支付只开一张）。主题只带单号与金额，不含个人信息。
 */
@Component
class PayMismatchListener {

    static final String CONSUMER = "cs.pay-amount-mismatch";
    static final String SOURCE_TYPE = "PAY_AMOUNT_MISMATCH";

    private final ConsumedEventGuard guard;
    private final CsCaseInternalApi cases;

    PayMismatchListener(ConsumedEventGuard guard, CsCaseInternalApi cases) {
        this.guard = guard;
        this.cases = cases;
    }

    @ApplicationModuleListener
    void on(PayAmountMismatch e) {
        if (!guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        cases.openSystemCase(new OpenSystemCaseCommand(
                SOURCE_TYPE, e.payNo(), e.orderNo(), null, e.userId(), e.sellerId(), subject(e), Priority.P1));
    }

    /** 内部工单主题（坐席可见，不发给买家）。 */
    static String subject(PayAmountMismatch e) {
        String paid = e.paidAmount() == null
                ? "unknown"
                : e.paidAmount().amount().toPlainString() + " "
                        + e.paidAmount().currency().getCurrencyCode();
        String expected = e.expectedAmount().amount().toPlainString() + " "
                + e.expectedAmount().currency().getCurrencyCode();
        String s = "Payment amount mismatch: order " + e.bizNo() + ", payment " + e.payNo() + ", expected " + expected
                + ", received " + paid + ". Order not advanced; verify, then collect the difference or refund.";
        return s.length() <= 255 ? s : s.substring(0, 255);
    }
}
