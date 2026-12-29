package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import com.yuanyuan.settlement.api.RecognitionPoint;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.domain.ClearingRules;
import com.yuanyuan.settlement.domain.Journal;
import com.yuanyuan.settlement.domain.Posting;
import com.yuanyuan.settlement.domain.PostingRules;
import com.yuanyuan.settlement.domain.SellerPostingRules;
import com.yuanyuan.settlement.infrastructure.LedgerMapper;
import com.yuanyuan.settlement.infrastructure.LedgerMapper.BalanceRow;
import com.yuanyuan.settlement.infrastructure.LedgerMapper.JournalRow;
import com.yuanyuan.settlement.infrastructure.LedgerMapper.PostingRow;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;

/**
 * 账本最小版（资金与结算 §5、§6；决定 #3）：订阅 PayFlowRecorded（现金侧）与 OrderPaid（业务侧，按子单）生成借贷平衡的凭证，
 * 以来源 eventId 幂等（uk_source_event），只追加不修改；LedgerQueryApi 只读查询。
 */
@Service
class LedgerService implements LedgerQueryApi {

    private static final Logger log = LoggerFactory.getLogger(LedgerService.class);
    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private final LedgerMapper ledger;
    private final RecognitionMapper recognitions;
    private final IdGenerator ids;
    private final Clock clock;
    private final OrderBizCodeQueryApi bizCodes;
    private final ClearingService clearing;

    LedgerService(
            LedgerMapper ledger,
            RecognitionMapper recognitions,
            IdGenerator ids,
            Clock clock,
            OrderBizCodeQueryApi bizCodes,
            ClearingService clearing) {
        this.ledger = ledger;
        this.recognitions = recognitions;
        this.ids = ids;
        this.clock = clock;
        this.bizCodes = bizCodes;
        this.clearing = clearing;
    }

    /**
     * 凭证的业务身份（平台 SPI 计划 A6，变更 platform-spi #45、#46）：触发事件带了 bizCode（子单级事件）就用它；
     * 否则按事件里的订单号依次查交易 {@link OrderBizCodeQueryApi}（子单号得子单身份，父单号得各子单的公共祖先），取第一个查到的；
     * 事件里没有订单号（与订单无关）或都查不到为空串。只存储与传递，不参与记账判定。
     */
    String bizCodeOf(String eventBizCode, String... orderNos) {
        if (eventBizCode != null && !eventBizCode.isBlank()) {
            return eventBizCode;
        }
        List<String> nos = java.util.Arrays.stream(orderNos)
                .filter(n -> n != null && !n.isBlank())
                .distinct()
                .toList();
        if (nos.isEmpty()) {
            return "";
        }
        Map<String, String> found = bizCodes.bizCodesByOrderNos(nos);
        for (String n : nos) {
            String c = found.get(n);
            if (c != null && !c.isBlank()) {
                return c;
            }
        }
        return "";
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    @Override
    public RevenueRecognitionView revenueRecognition(String orderNo) {
        RecognitionMapper.RecognitionRow r = orderNo == null ? null : recognitions.find(orderNo.trim());
        if (r == null) {
            return null;
        }
        Currency cur = Currency.getInstance(r.currency == null ? SiteContext.currencyCode() : r.currency);
        Money booked = Money.of(nzd(r.deferredBooked), cur);
        Money recognized = Money.of(nzd(r.recognized), cur);
        Money before = Money.of(nzd(r.refundedBefore), cur);
        Money after = Money.of(nzd(r.refundedAfter), cur);
        return new RevenueRecognitionView(
                r.orderNo,
                r.sellerId,
                booked,
                recognized,
                before,
                after,
                booked.minus(recognized).minus(before).minus(Money.of(nzd(r.disputeReversed), cur)),
                r.point == null ? null : RecognitionPoint.valueOf(r.point),
                r.recognizedAt == null ? null : r.recognizedAt.toInstant(ZoneOffset.UTC));
    }

    private static BigDecimal nzd(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    @ApplicationModuleListener
    void on(PayFlowRecorded e) {
        Journal j = PostingRules.forPayFlow(e);
        if (j == null) {
            log.info("pay flow {} type {} needs no journal", e.flowNo(), e.type());
            return;
        }
        // 事件带支付单的业务身份（父单级 = 各子单公共祖先，platform-spi #20），与按父单号查交易结果相同；
        // A4 之前登记、未投递的旧事件为空串时仍按父单号查；提现等没有订单号的留空（A7，platform-spi #61）
        post(j.withBizCode(bizCodeOf(e.bizCode(), e.parentOrderNo())));
    }

    @ApplicationModuleListener
    void on(OrderPaid e) {
        try {
            // 全零子单不出凭证，但仍建收入确认台账行（INSERT IGNORE 幂等），后续发货转收入 / 退款按台账判定，不会因缺行重试
            CooperationMode mode = e.cooperationMode();
            List<ClearingRules.Entry> entries = mode == CooperationMode.SELF ? List.of() : clearing.sale(e);
            Journal j = mode.platformIsSeller()
                    ? PostingRules.forOrderPaid(e)
                    : SellerPostingRules.forOrderPaid(e, ClearingService.totals(entries));
            if (j == null || post(j.withBizCode(bizCodeOf(e.bizCode(), e.bizNo())))) {
                Money deferred = PostingRules.deferredOf(e);
                int inserted = recognitions.insert(
                        e.bizNo(),
                        e.sellerId(),
                        e.parentOrderNo(),
                        deferred.currency().getCurrencyCode(),
                        deferred.amount(),
                        e.payAmount().amount(),
                        PostingRules.taxOf(e).amount(),
                        mode,
                        now());
                if (inserted > 0) {
                    clearing.save(
                            new ClearingService.Owner(e.sellerId(), e.bizNo(), e.parentOrderNo(), null),
                            e.bizNo(),
                            e.eventId(),
                            entries);
                }
            }
        } catch (BizException ex) {
            // 明细与实付不一致：消费失败、告警，事件留在发布登记中待人工处理
            log.error("ledger posting for OrderPaid {} failed: {}", e.bizNo(), ex.getMessage());
            throw ex;
        }
    }

    /** 写凭证与分录（在监听器事务内）；重复事件影响 0 行直接返回。 */
    boolean post(Journal j) {
        return postNo(j) != null;
    }

    /** @return 新凭证号；重复事件返回 null */
    String postNo(Journal j) {
        String journalNo = "JN" + ids.nextId();
        LocalDateTime now = now();
        LocalDateTime at = j.occurredAt() == null ? now : LocalDateTime.ofInstant(j.occurredAt(), ZoneOffset.UTC);
        if (ledger.insertJournalIgnore(
                        ids.nextId(), journalNo, j.bizType(), j.bizNo(), j.bizCode(), j.sourceEventId(), at, now)
                == 0) {
            return null;
        }
        for (Posting p : j.postings()) {
            ledger.insertPosting(
                    ids.nextId(),
                    journalNo,
                    p.accountCode(),
                    p.direction(),
                    p.amount().amount(),
                    p.amount().currency().getCurrencyCode());
        }
        return journalNo;
    }

    @Override
    public List<JournalView> journalsByBiz(String bizType, String bizNo) {
        if (bizNo == null || bizNo.isBlank()) {
            return List.of();
        }
        List<JournalRow> js = ledger.journalsByBiz(bizType == null || bizType.isBlank() ? null : bizType, bizNo.trim());
        if (js.isEmpty()) {
            return List.of();
        }
        Map<String, List<PostingRow>> ps = ledger
                .postingsOf(js.stream().map(j -> j.journalNo).toList())
                .stream()
                .collect(Collectors.groupingBy(p -> p.journalNo));
        return js.stream()
                .map(j -> new JournalView(
                        j.journalNo,
                        j.bizType,
                        j.bizNo,
                        j.sourceEventId,
                        j.reversalOfJournalNo,
                        j.occurredAt.toInstant(ZoneOffset.UTC),
                        ps.getOrDefault(j.journalNo, List.of()).stream()
                                .map(p -> new PostingView(p.accountCode, p.direction, money(p.amount, p.currency)))
                                .toList()))
                .toList();
    }

    @Override
    public List<AccountBalanceView> balances(Instant asOf, String accountPrefix) {
        Instant t = asOf == null ? clock.instant() : asOf;
        String prefix = accountPrefix == null || accountPrefix.isBlank() ? null : accountPrefix.trim();
        return ledger.balances(LocalDateTime.ofInstant(t, ZoneOffset.UTC), prefix).stream()
                .map(LedgerService::view)
                .toList();
    }

    @Override
    public List<AccountBalanceView> dailySummary(LocalDate businessDay) {
        LocalDateTime from =
                LocalDateTime.ofInstant(businessDay.atStartOfDay(BUSINESS_ZONE).toInstant(), ZoneOffset.UTC);
        LocalDateTime to = LocalDateTime.ofInstant(
                businessDay.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant(), ZoneOffset.UTC);
        List<AccountBalanceView> rows =
                ledger.movements(from, to).stream().map(LedgerService::view).toList();
        Money zero = Money.zero(SiteContext.currency());
        Money d = rows.stream().map(AccountBalanceView::debit).reduce(zero, Money::plus);
        Money c = rows.stream().map(AccountBalanceView::credit).reduce(zero, Money::plus);
        if (d.compareTo(c) != 0) {
            log.error("ledger unbalanced on {}: debit {} credit {}", businessDay, d.toPlainString(), c.toPlainString());
            throw new BizException(SettlementError.SETTLE_LEDGER_UNBALANCED);
        }
        return rows;
    }

    private static AccountBalanceView view(BalanceRow r) {
        Money d = money(r.debit, r.currency);
        Money c = money(r.credit, r.currency);
        return new AccountBalanceView(r.accountCode, d, c, d.minus(c));
    }

    private static Money money(BigDecimal a, String currency) {
        return Money.of(
                a == null ? BigDecimal.ZERO : a,
                Currency.getInstance(currency == null ? SiteContext.currencyCode() : currency));
    }
}
