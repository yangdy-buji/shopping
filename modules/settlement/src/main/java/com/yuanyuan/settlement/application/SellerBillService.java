package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.settlement.api.OpsSettlementApi;
import com.yuanyuan.settlement.api.SellerSettlementApi;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.domain.ClearingRules.Entry;
import com.yuanyuan.settlement.domain.ClearingRules.EntryType;
import com.yuanyuan.settlement.domain.PostingRules;
import com.yuanyuan.settlement.domain.SellerPostingRules;
import com.yuanyuan.settlement.infrastructure.ClearingMapper;
import com.yuanyuan.settlement.infrastructure.ClearingMapper.RuleRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper.AdjustmentRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper.BalanceRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper.BillRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper.EntryViewRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper.HoldRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 商家出账、付款登记、调账与扣点规则（资金与结算 §4.1、§7；iteration-5 #1064）。
 *
 * <p>出账 = 把该商家到期、未暂停的清分归入一张结算单；净额不为正就不出，清分原样留到下期抵扣，所以不需要单独的结转与欠款金额。
 * 付款登记与调账通过时记账，出账本身不动账。
 */
@Service
class SellerBillService implements SellerSettlementApi, OpsSettlementApi {

    private static final Logger log = LoggerFactory.getLogger(SellerBillService.class);
    private static final Set<String> SCOPES = Set.of("PLATFORM", "CATEGORY", "SELLER", "OFFER");

    private final SellerBillMapper bills;
    private final ClearingMapper rules;
    private final ClearingService clearing;
    private final LedgerService ledger;
    private final DisputeChargeService disputeCharges;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    SellerBillService(
            SellerBillMapper bills,
            ClearingMapper rules,
            ClearingService clearing,
            LedgerService ledger,
            DisputeChargeService disputeCharges,
            IdGenerator ids,
            Clock clock,
            TransactionTemplate tx) {
        this.bills = bills;
        this.rules = rules;
        this.clearing = clearing;
        this.ledger = ledger;
        this.disputeCharges = disputeCharges;
        this.ids = ids;
        this.clock = clock;
        this.tx = tx;
    }

    // ---- 出账 ----

    /**
     * 为各商家出上月的结算单（截至本月 1 日零点，站点业务时区）。每天都跑：当天失败或净额不为正的商家之后还会补出，已出过的不重复。
     *
     * @return 本次出的结算单数
     */
    int createMonthlyBills() {
        LocalDate firstOfMonth = YearMonth.from(clock.instant().atZone(SiteContext.businessZone()))
                .atDay(1);
        LocalDateTime cutoff =
                utc(firstOfMonth.atStartOfDay(SiteContext.businessZone()).toInstant());
        LocalDate periodEnd = firstOfMonth.minusDays(1);
        int created = 0;
        for (long sellerId : bills.sellersDue(cutoff)) {
            try {
                if (bills.monthlyBills(sellerId, periodEnd) == 0 && bill(sellerId, "MONTHLY", cutoff, periodEnd, 0)) {
                    created++;
                }
            } catch (RuntimeException e) {
                log.error("monthly settlement bill failed: seller={}, periodEnd={}", sellerId, periodEnd, e);
            }
        }
        return created;
    }

    private boolean bill(long sellerId, String source, LocalDateTime cutoff, LocalDate periodEnd, long operator) {
        return Boolean.TRUE.equals(
                tx.execute(s -> insertBill(sellerId, source, cutoff, periodEnd, operator, s::setRollbackOnly) != null));
    }

    /** @return 结算单号；没有可付的先回滚再返回 null */
    private String insertBill(
            long sellerId, String source, LocalDateTime cutoff, LocalDate periodEnd, long operator, Runnable rollback) {
        LocalDateTime now = now();
        long id = ids.nextId();
        String billNo = "SB" + id;
        String currency = SiteContext.currencyCode();
        bills.claim(sellerId, currency, billNo, cutoff, now);
        BillRow b = bills.totals(billNo);
        if (b.entryCount == 0 || b.netAmount.signum() <= 0) {
            rollback.run();
            return null;
        }
        b.id = id;
        b.billNo = billNo;
        b.sellerId = sellerId;
        b.source = source;
        b.periodStart = b.firstSettleAt
                .toInstant(ZoneOffset.UTC)
                .atZone(SiteContext.businessZone())
                .toLocalDate();
        b.periodEnd = periodEnd;
        b.currency = currency;
        b.createdBy = operator;
        b.createdAt = now;
        bills.insertBill(b);
        return billNo;
    }

    @Override
    @Transactional
    public BillView createBill(long sellerId, long operatorId) {
        requireThirdParty(sellerId);
        String billNo = insertBill(sellerId, "MANUAL", now(), today(), operatorId, () -> {
            throw new BizException(SettlementError.SETTLE_BILL_EMPTY);
        });
        return view(requireBill(billNo));
    }

    @Override
    @Transactional
    public BillView payBill(String billNo, LocalDate paidOn, String reference, long operatorId) {
        BillRow b = requireBill(billNo);
        String ref = text(reference, 64);
        if (paidOn == null || paidOn.isAfter(today())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        if (bills.heldOrders(b.billNo) > 0) {
            throw new BizException(SettlementError.SETTLE_BILL_ON_HOLD);
        }
        close(b, "PAID", paidOn, ref, operatorId, null);
        bills.settleEntries(b.billNo, now());
        ledger.post(
                SellerPostingRules.forBillPaid(b.billNo, b.sellerId, clock.instant(), money(b.netAmount, b.currency)));
        return view(requireBill(billNo));
    }

    @Override
    @Transactional
    public BillView voidBill(String billNo, String reason, long operatorId) {
        BillRow b = requireBill(billNo);
        close(b, "VOID", null, null, operatorId, text(reason, 255));
        bills.returnEntries(b.billNo, now());
        return view(requireBill(billNo));
    }

    private void close(BillRow b, String status, LocalDate paidOn, String ref, long operator, String reason) {
        if (bills.closeBill(b.billNo, status, paidOn, ref, operator, reason, now()) == 0) {
            throw new BizException(SettlementError.SETTLE_BILL_STATE);
        }
    }

    // ---- 暂停与调账 ----

    @Override
    @Transactional
    public void releaseHold(String holdType, String refNo, String reason, long operatorId) {
        if (bills.releaseHoldByRef(holdType, refNo, text(reason, 255), operatorId, now()) == 0) {
            throw new BizException(SettlementError.SETTLE_HOLD_NOT_FOUND);
        }
    }

    @Override
    public List<DisputeCharge> chargeDispute(String disputeNo, String reason, long operatorId) {
        return disputeCharges.charge(disputeNo, text(reason, 255), operatorId);
    }

    @Override
    @Transactional
    public AdjustmentView createAdjustment(long sellerId, Money amount, String reason, long operatorId) {
        requireThirdParty(sellerId);
        if (amount == null || amount.isZero() || !amount.currency().equals(SiteContext.currency())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        AdjustmentRow a = new AdjustmentRow();
        a.id = ids.nextId();
        a.adjustmentNo = "SA" + a.id;
        a.sellerId = sellerId;
        a.amount = amount.amount();
        a.currency = amount.currency().getCurrencyCode();
        a.reason = text(reason, 500);
        a.createdBy = operatorId;
        a.createdAt = now();
        bills.insertAdjustment(a);
        return view(bills.adjustment(a.adjustmentNo));
    }

    @Override
    @Transactional
    public AdjustmentView reviewAdjustment(String adjustmentNo, boolean approved, long reviewerId) {
        AdjustmentRow a = bills.adjustment(adjustmentNo);
        if (a == null) {
            throw new BizException(SettlementError.SETTLE_ADJUSTMENT_NOT_FOUND);
        }
        if (a.createdBy == reviewerId) {
            throw new BizException(SettlementError.SETTLE_REVIEW_REQUIRED);
        }
        if (bills.reviewAdjustment(adjustmentNo, approved ? "APPROVED" : "REJECTED", reviewerId, now()) == 0) {
            throw new BizException(SettlementError.SETTLE_ADJUSTMENT_STATE);
        }
        if (approved) {
            Money amount = money(a.amount, a.currency);
            Money zero = Money.zero(amount.currency());
            clearing.save(
                    new ClearingService.Owner(a.sellerId, null, null, null),
                    a.adjustmentNo,
                    "settlement:adjustment:" + a.adjustmentNo,
                    List.of(new Entry(EntryType.ADJUSTMENT, 0, amount, zero, zero, zero, BigDecimal.ZERO, null, null)));
            ledger.post(SellerPostingRules.forAdjustment(a.adjustmentNo, a.sellerId, clock.instant(), amount));
        }
        return view(bills.adjustment(adjustmentNo));
    }

    // ---- 扣点规则 ----

    @Override
    @Transactional(readOnly = true)
    public List<CommissionRuleView> commissionRules() {
        LocalDateTime now = now();
        return rules.rules().stream().map(r -> view(r, now)).toList();
    }

    @Override
    @Transactional
    public CommissionRuleView saveCommissionRule(CommissionRuleCommand cmd) {
        LocalDateTime now = now();
        boolean platform = "PLATFORM".equals(cmd.scopeType());
        if (!SCOPES.contains(cmd.scopeType()) || (platform ? cmd.scopeId() != 0 : cmd.scopeId() <= 0)) {
            throw invalidRule("scope", String.valueOf(cmd.scopeType()));
        }
        if ("SELLER".equals(cmd.scopeType())) {
            requireThirdParty(cmd.scopeId());
        }
        BigDecimal minFee = cmd.minFee() == null ? BigDecimal.ZERO : cmd.minFee();
        if (cmd.rate() == null
                || cmd.rate().signum() < 0
                || cmd.rate().compareTo(BigDecimal.ONE) >= 0
                || cmd.rate().stripTrailingZeros().scale() > 4
                || minFee.signum() < 0) {
            throw invalidRule("rate");
        }
        LocalDateTime from = cmd.effectiveFrom() == null ? now : utc(cmd.effectiveFrom());
        if (from.isBefore(now)) {
            throw invalidRule("effectiveFrom");
        }
        RuleRow r = new RuleRow();
        r.id = ids.nextId();
        r.scopeType = cmd.scopeType();
        r.scopeId = cmd.scopeId();
        r.rate = cmd.rate();
        r.minFee = minFee;
        r.includeFreight = cmd.includeFreight();
        r.version = rules.maxRuleVersion(r.scopeType, r.scopeId) + 1;
        r.effectiveFrom = from;
        r.status = "ACTIVE";
        r.createdBy = cmd.operatorId();
        r.createdAt = now;
        rules.insertRule(r);
        rules.endRulesBefore(r.scopeType, r.scopeId, r.id, from);
        return view(r, now);
    }

    @Override
    @Transactional
    public void retireCommissionRule(long ruleId) {
        RuleRow r = rules.lockRule(ruleId);
        LocalDateTime now = now();
        if (r == null || "ENDED".equals(state(r, now))) {
            throw new BizException(SettlementError.SETTLE_COMMISSION_RULE_NOT_FOUND);
        }
        if ("PLATFORM".equals(r.scopeType)) {
            throw new BizException(SettlementError.SETTLE_COMMISSION_RULE_DEFAULT);
        }
        if (r.effectiveFrom.isAfter(now)) {
            rules.reopenRulesEndedAt(r.scopeType, r.scopeId, r.effectiveFrom); // 撤销待生效版本，被它接替的旧版本继续有效
        }
        rules.retireRule(ruleId, now);
    }

    // ---- 查询 ----

    @Override
    @Transactional(readOnly = true)
    public BalanceView balance(long sellerId) {
        return balances(sellerId).getOrDefault(sellerId, balanceOf(sellerId, Map.of()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<BalanceView> balances() {
        return List.copyOf(balances(null).values());
    }

    private Map<Long, BalanceView> balances(Long sellerId) {
        Map<Long, Map<String, BigDecimal>> bySeller = new LinkedHashMap<>();
        for (BalanceRow r : bills.balances(sellerId, now())) {
            if (SiteContext.currencyCode().equals(r.currency)) {
                bySeller.computeIfAbsent(r.sellerId, k -> new LinkedHashMap<>()).put(r.viewStatus, r.amount);
            }
        }
        Map<Long, BalanceView> out = new LinkedHashMap<>();
        for (long id : new TreeSet<>(bySeller.keySet())) {
            out.put(id, balanceOf(id, bySeller.get(id)));
        }
        return out;
    }

    private static BalanceView balanceOf(long sellerId, Map<String, BigDecimal> m) {
        String c = SiteContext.currencyCode();
        return new BalanceView(
                sellerId,
                money(m.get("PENDING"), c),
                money(m.get("HELD"), c),
                money(m.get("DUE"), c),
                money(m.get("BILLED"), c),
                money(m.get("SETTLED"), c));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<EntryView> entries(long sellerId, EntryFilter f, PageQuery page) {
        String order = blankToNull(f.orderNo());
        String bill = blankToNull(f.billNo());
        String status = blankToNull(f.status());
        LocalDateTime now = now();
        return PageResult.of(
                bills.entries(sellerId, order, bill, status, now, page.offset(), page.size()).stream()
                        .map(SellerBillService::view)
                        .toList(),
                bills.countEntries(sellerId, order, bill, status, now),
                page);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<BillView> bills(long sellerId, String status, PageQuery page) {
        return bills(Long.valueOf(sellerId), status, page);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<BillView> bills(Long sellerId, String status, PageQuery page) {
        String st = blankToNull(status);
        return PageResult.of(
                bills.bills(sellerId, st, page.offset(), page.size()).stream()
                        .map(this::view)
                        .toList(),
                bills.countBills(sellerId, st),
                page);
    }

    @Override
    @Transactional(readOnly = true)
    public BillView bill(long sellerId, String billNo) {
        BillRow b = requireBill(billNo);
        if (b.sellerId != sellerId) {
            throw new BizException(SettlementError.SETTLE_BILL_NOT_FOUND);
        }
        return view(b);
    }

    @Override
    @Transactional(readOnly = true)
    public List<HoldView> holds(long sellerId) {
        return holds(Long.valueOf(sellerId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<HoldView> holds(Long sellerId) {
        return bills.openHolds(sellerId).stream().map(SellerBillService::view).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AdjustmentView> adjustments(Long sellerId, PageQuery page) {
        return PageResult.of(
                bills.adjustments(sellerId, page.offset(), page.size()).stream()
                        .map(SellerBillService::view)
                        .toList(),
                bills.countAdjustments(sellerId),
                page);
    }

    // ---- 转换 ----

    private BillView view(BillRow b) {
        String c = b.currency;
        return new BillView(
                b.billNo,
                b.sellerId,
                b.source,
                b.periodStart,
                b.periodEnd,
                b.entryCount,
                money(b.saleAmount, c),
                money(b.refundAmount, c),
                money(b.commission, c),
                money(b.otherFee, c),
                money(b.adjustment, c),
                money(b.netAmount, c),
                b.status,
                b.paidOn,
                b.payReference,
                b.closeReason,
                "CREATED".equals(b.status) ? bills.heldOrders(b.billNo) : 0,
                instant(b.createdAt),
                b.payoutError);
    }

    private static EntryView view(EntryViewRow e) {
        String c = e.currency;
        return new EntryView(
                e.entryNo,
                e.orderNo,
                e.bizNo,
                e.entryType,
                money(e.sellerIncome, c),
                money(e.commission, c),
                money(e.otherFee, c),
                money(e.sellerAmount, c),
                e.commissionRate,
                e.viewStatus,
                instant(e.settleAt),
                e.billNo,
                instant(e.createdAt));
    }

    private static HoldView view(HoldRow h) {
        return new HoldView(
                h.holdType,
                h.refNo,
                h.sellerId,
                h.orderNo,
                money(h.amount, h.currency),
                instant(h.createdAt),
                Boolean.TRUE.equals(h.lost));
    }

    private static AdjustmentView view(AdjustmentRow a) {
        return new AdjustmentView(
                a.adjustmentNo,
                a.sellerId,
                money(a.amount, a.currency),
                a.reason,
                a.status,
                a.createdBy,
                a.reviewedBy,
                instant(a.createdAt));
    }

    private static CommissionRuleView view(RuleRow r, LocalDateTime now) {
        return new CommissionRuleView(
                r.id,
                r.scopeType,
                r.scopeId,
                r.rate,
                r.minFee,
                Boolean.TRUE.equals(r.includeFreight),
                r.version,
                state(r, now),
                instant(r.effectiveFrom),
                instant(r.effectiveTo),
                instant(r.createdAt));
    }

    private static String state(RuleRow r, LocalDateTime now) {
        if (!"ACTIVE".equals(r.status) || (r.effectiveTo != null && !r.effectiveTo.isAfter(now))) {
            return "ENDED";
        }
        return r.effectiveFrom.isAfter(now) ? "SCHEDULED" : "CURRENT";
    }

    BillRow requireBill(String billNo) {
        BillRow b = billNo == null ? null : bills.bill(billNo);
        if (b == null) {
            throw new BizException(SettlementError.SETTLE_BILL_NOT_FOUND);
        }
        return b;
    }

    private static void requireThirdParty(long sellerId) {
        if (sellerId <= 0 || sellerId == PostingRules.SELF_SELLER_ID) {
            throw new BizException(SettlementError.SETTLE_SELLER_INVALID);
        }
    }

    private static BizException invalidRule(String variant, Object... args) {
        return new BizException(
                SettlementError.SETTLE_COMMISSION_RULE_INVALID,
                MessageText.variant(SettlementError.SETTLE_COMMISSION_RULE_INVALID, variant, args));
    }

    private static String text(String v, int max) {
        String t = v == null ? "" : v.strip();
        if (t.isEmpty() || t.length() > max) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return t;
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }

    private static Money money(BigDecimal v, String currency) {
        return Money.of(v == null ? BigDecimal.ZERO : v, Currency.getInstance(currency));
    }

    private LocalDate today() {
        return clock.instant().atZone(SiteContext.businessZone()).toLocalDate();
    }

    private LocalDateTime now() {
        return utc(clock.instant());
    }

    private static LocalDateTime utc(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
