package com.yuanyuan.web.admin.settlement;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 资金与结算 · 账本查询（管理后台页面 20“账本科目余额”的一期最小版；退出演示核对“订单金额、税额与账本合同负债逐笔一致”）。
 * 只读，权限点 settlement:read（资金查看，敏感）；读操作不写审计。
 */
@Tag(name = "admin-settlement-ledger")
@RestController
@RequestMapping("/api/admin/v1/settlement/ledger")
@RequirePermission(Permissions.SETTLEMENT_READ)
class LedgerAdminController {

    private final LedgerQueryApi ledger;

    LedgerAdminController(LedgerQueryApi ledger) {
        this.ledger = ledger;
    }

    /** 金额 JSON（API 与鉴权规范 §2）：amount 为字符串。 */
    record MoneyJson(String amount, String currency) {
        static MoneyJson of(Money m) {
            return m == null
                    ? null
                    : new MoneyJson(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record PostingJson(String accountCode, String direction, MoneyJson amount) {}

    record JournalJson(
            String journalNo,
            String bizType,
            String bizNo,
            String sourceEventId,
            String reversalOfJournalNo,
            Instant occurredAt,
            List<PostingJson> postings) {}

    record BalanceJson(String accountCode, MoneyJson debit, MoneyJson credit, MoneyJson balance) {}

    @Operation(
            summary = "按业务单号查凭证与分录（bizNo：子单号、父单号、退款单号、包裹号或赔付单号；"
                    + "bizType 可选：PAY / REVENUE / REFUND / ADJUSTMENT / FEE / LOGISTICS / COMPENSATION）")
    @GetMapping("/journals")
    List<JournalJson> journals(@RequestParam String bizNo, @RequestParam(required = false) String bizType) {
        return ledger.journalsByBiz(bizType, bizNo).stream()
                .map(j -> new JournalJson(
                        j.journalNo(),
                        j.bizType(),
                        j.bizNo(),
                        j.sourceEventId(),
                        j.reversalOfJournalNo(),
                        j.occurredAt(),
                        j.postings().stream()
                                .map(p -> new PostingJson(p.accountCode(), p.direction(), MoneyJson.of(p.amount())))
                                .toList()))
                .toList();
    }

    @Operation(summary = "科目余额（截至 asOf，默认当前；accountPrefix 如 DEFERRED_REVENUE）")
    @GetMapping("/balances")
    List<BalanceJson> balances(
            @RequestParam(required = false) String asOf, @RequestParam(required = false) String accountPrefix) {
        Instant at;
        try {
            at = asOf == null || asOf.isBlank() ? null : Instant.parse(asOf);
        } catch (DateTimeParseException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return ledger.balances(at, accountPrefix).stream()
                .map(LedgerAdminController::balance)
                .toList();
    }

    @Operation(summary = "业务日（America/Los_Angeles）分录发生额汇总；借贷不平时 500 SETTLE_LEDGER_UNBALANCED")
    @GetMapping("/daily-summary")
    List<BalanceJson> dailySummary(@RequestParam String businessDay) {
        LocalDate day;
        try {
            day = LocalDate.parse(businessDay);
        } catch (DateTimeParseException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return ledger.dailySummary(day).stream()
                .map(LedgerAdminController::balance)
                .toList();
    }

    /**
     * @param deferredBalance 剩余合同负债
     * @param point SHIPPED / DELIVERED，尚未发货或签收（未锁定）为空
     */
    record RevenueRecognitionJson(
            String orderNo,
            String sellerId,
            MoneyJson deferredBooked,
            MoneyJson recognized,
            MoneyJson refundedBeforeRecognition,
            MoneyJson refundedAfterRecognition,
            MoneyJson deferredBalance,
            String point,
            Instant recognizedAt) {}

    @Operation(summary = "子单收入确认核对（合同负债入账、已转收入、确认前后退款冲减、确认时点）；无凭证 404 SETTLE_JOURNAL_NOT_FOUND")
    @GetMapping("/revenue-recognition")
    RevenueRecognitionJson revenueRecognition(@RequestParam String orderNo) {
        LedgerQueryApi.RevenueRecognitionView v = ledger.revenueRecognition(orderNo);
        if (v == null) {
            throw new BizException(com.yuanyuan.settlement.api.SettlementError.SETTLE_JOURNAL_NOT_FOUND);
        }
        return new RevenueRecognitionJson(
                v.orderNo(),
                String.valueOf(v.sellerId()),
                MoneyJson.of(v.deferredBooked()),
                MoneyJson.of(v.recognized()),
                MoneyJson.of(v.refundedBeforeRecognition()),
                MoneyJson.of(v.refundedAfterRecognition()),
                MoneyJson.of(v.deferredBalance()),
                v.point() == null ? null : v.point().name(),
                v.recognizedAt());
    }

    private static BalanceJson balance(LedgerQueryApi.AccountBalanceView b) {
        return new BalanceJson(
                b.accountCode(), MoneyJson.of(b.debit()), MoneyJson.of(b.credit()), MoneyJson.of(b.balance()));
    }
}
