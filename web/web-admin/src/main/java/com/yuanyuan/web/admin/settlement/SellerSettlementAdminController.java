package com.yuanyuan.web.admin.settlement;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.payment.api.SellerPayoutApi;
import com.yuanyuan.settlement.api.OpsSettlementApi;
import com.yuanyuan.settlement.api.SellerBillPayoutApi;
import com.yuanyuan.settlement.api.SellerSettlementApi;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.settlement.LedgerAdminController.MoneyJson;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 资金与结算 · 商家结算（iteration-5 #1064）：扣点规则、余额、结算单、暂停与调账。查看用 settlement:read，写操作用 settlement:seller，
 * 与审计同一事务。
 */
@Tag(name = "admin-seller-settlement")
@RestController
@RequestMapping("/api/admin/v1/settlement/sellers")
@RequirePermission(Permissions.SETTLEMENT_READ)
class SellerSettlementAdminController {

    private static final String TRANSFER = "TRANSFER";
    private static final String RECORD = "RECORD";

    private final OpsSettlementApi ops;
    private final SellerSettlementApi sellers;
    private final MerchantApi merchants;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final SellerBillPayoutApi billPayouts;
    private final SellerPayoutApi payouts;

    SellerSettlementAdminController(
            OpsSettlementApi ops,
            SellerSettlementApi sellers,
            MerchantApi merchants,
            AuditApi audit,
            TransactionTemplate tx,
            SellerBillPayoutApi billPayouts,
            SellerPayoutApi payouts) {
        this.ops = ops;
        this.sellers = sellers;
        this.merchants = merchants;
        this.audit = audit;
        this.tx = tx;
        this.billPayouts = billPayouts;
        this.payouts = payouts;
    }

    record SellerBalanceJson(
            String sellerId,
            String sellerName,
            MoneyJson pending,
            MoneyJson held,
            MoneyJson due,
            MoneyJson billed,
            MoneyJson settled) {}

    /** @param payMethods 这家商家可用的付款方式：TRANSFER 在线转账、RECORD 登记线下付款（#1074） */
    record SellerBillJson(
            String billNo,
            String sellerId,
            String sellerName,
            String source,
            LocalDate periodStart,
            LocalDate periodEnd,
            int entryCount,
            MoneyJson saleAmount,
            MoneyJson refundAmount,
            MoneyJson commission,
            MoneyJson otherFee,
            MoneyJson adjustment,
            MoneyJson netAmount,
            String status,
            LocalDate paidOn,
            String payReference,
            String closeReason,
            int heldOrders,
            Instant createdAt,
            String payoutError,
            List<String> payMethods) {}

    /**
     * @param available 本站点能否经渠道转账
     * @param status NONE 没开户 / ONBOARDING 资料没交齐 / REVIEWING 渠道审核中 / ACTIVE 可收款 / DISABLED 停用
     * @param requirements 渠道还要商家补的资料名称
     */
    record SellerPayoutJson(
            boolean available,
            String provider,
            String channelAccountId,
            String status,
            List<String> requirements,
            Instant checkedAt,
            List<SellerTransferJson> transfers) {}

    /** @param kind TRANSFER 转给商家 / REVERSAL 撤回；@param status PENDING / DONE / FAILED */
    record SellerTransferJson(
            String transferNo,
            String kind,
            String billNo,
            MoneyJson amount,
            String status,
            String channelId,
            String failCode,
            Instant createdAt,
            Instant finishedAt) {}

    /** @param requestNo 页面生成的请求号，重复提交只撤回一次 */
    record RecoverTransferRequest(String requestNo, String amount, String reason) {}

    record SellerEntryJson(
            String entryNo,
            String orderNo,
            String bizNo,
            String entryType,
            MoneyJson sellerIncome,
            MoneyJson commission,
            MoneyJson otherFee,
            MoneyJson sellerAmount,
            BigDecimal commissionRate,
            String status,
            Instant settleAt,
            String billNo,
            Instant createdAt) {}

    record SellerHoldJson(
            String holdType,
            String refNo,
            String sellerId,
            String sellerName,
            String orderNo,
            MoneyJson amount,
            Instant heldAt,
            boolean lost) {}

    /** @param amount 向该商家收取的金额，正数 */
    record DisputeChargeJson(String sellerId, String orderNo, MoneyJson amount) {}

    record SellerAdjustmentJson(
            String adjustmentNo,
            String sellerId,
            String sellerName,
            MoneyJson amount,
            String reason,
            String status,
            String createdBy,
            String reviewedBy,
            Instant createdAt) {}

    record CommissionRuleJson(
            String id,
            String scopeType,
            String scopeId,
            BigDecimal rate,
            MoneyJson minFee,
            boolean includeFreight,
            int version,
            String state,
            Instant effectiveFrom,
            Instant effectiveTo,
            Instant createdAt) {}

    /** @param rate 0.1 = 10%；@param minFee 每件最低扣点金额，可空；@param effectiveFrom 空为立即 */
    record SaveCommissionRuleRequest(
            String scopeType,
            String scopeId,
            BigDecimal rate,
            String minFee,
            Boolean includeFreight,
            Instant effectiveFrom) {}

    record PayBillRequest(LocalDate paidOn, String reference) {}

    record SettlementReasonRequest(String reason) {}

    /** @param amount 正数补给商家，负数向商家收取 */
    record CreateAdjustmentRequest(String amount, String reason) {}

    record ReviewAdjustmentRequest(boolean approved) {}

    // ---- 扣点规则 ----

    @Operation(operationId = "commissionRules", summary = "扣点规则（含历史版本）；优先级 商品 > 商家 > 类目 > 平台默认")
    @GetMapping("/commission-rules")
    List<CommissionRuleJson> commissionRules() {
        return ops.commissionRules().stream().map(this::json).toList();
    }

    @Operation(operationId = "commissionRuleSave", summary = "新增扣点版本，自生效时间起接替同一对象的旧版本；已付款订单不变")
    @PostMapping("/commission-rules")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    CommissionRuleJson saveCommissionRule(@RequestBody SaveCommissionRuleRequest req, HttpServletRequest http) {
        long operator = operator(http);
        long scopeId = "PLATFORM".equals(req.scopeType()) ? 0 : id(req.scopeId());
        if ("SELLER".equals(req.scopeType())) {
            merchants.getSeller(scopeId); // 不存在即 404
        }
        BigDecimal minFee = req.minFee() == null || req.minFee().isBlank()
                ? null
                : money(req.minFee()).amount();
        return json(write(
                () -> ops.saveCommissionRule(new OpsSettlementApi.CommissionRuleCommand(
                        req.scopeType(),
                        scopeId,
                        req.rate(),
                        minFee,
                        !Boolean.FALSE.equals(req.includeFreight()),
                        req.effectiveFrom(),
                        operator)),
                r -> new AuditEntry(
                        "settlement:commission-rule:save",
                        "COMMISSION_RULE",
                        String.valueOf(r.id()),
                        "SELLER".equals(r.scopeType()) ? r.scopeId() : null,
                        detail(
                                "scopeType", r.scopeType(),
                                "scopeId", String.valueOf(r.scopeId()),
                                "rate", r.rate().toPlainString(),
                                "minFee", r.minFee().toPlainString(),
                                "includeFreight", r.includeFreight(),
                                "effectiveFrom", r.effectiveFrom().toString()),
                        null),
                http));
    }

    @Operation(operationId = "commissionRuleRetire", summary = "停用扣点规则（立即到期；未生效的作废）；平台默认规则不能停用")
    @PostMapping("/commission-rules/{ruleId}/retire")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    void retireCommissionRule(
            @PathVariable String ruleId, @RequestBody SettlementReasonRequest req, HttpServletRequest http) {
        write(
                () -> {
                    ops.retireCommissionRule(id(ruleId));
                    return ruleId;
                },
                r -> new AuditEntry(
                        "settlement:commission-rule:retire", "COMMISSION_RULE", r, null, Map.of(), reason(req)),
                http);
    }

    // ---- 余额与明细 ----

    @Operation(operationId = "sellerSettlementBalances", summary = "各商家货款余额：未到期、暂停、可结算、待付款、已付款")
    @GetMapping("/balances")
    List<SellerBalanceJson> balances() {
        Names names = new Names();
        return ops.balances().stream()
                .map(b -> new SellerBalanceJson(
                        String.valueOf(b.sellerId()),
                        names.of(b.sellerId()),
                        MoneyJson.of(b.pending()),
                        MoneyJson.of(b.held()),
                        MoneyJson.of(b.due()),
                        MoneyJson.of(b.billed()),
                        MoneyJson.of(b.settled())))
                .toList();
    }

    @Operation(
            operationId = "sellerSettlementEntries",
            summary = "商家清分明细；status：PENDING 未到期 / HELD 暂停 / DUE 可结算 / BILLED 待付款 / SETTLED 已付款")
    @GetMapping("/{sellerId}/entries")
    PageResult<SellerEntryJson> entries(
            @PathVariable String sellerId,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String billNo,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return sellers.entries(
                        id(sellerId),
                        new SellerSettlementApi.EntryFilter(orderNo, billNo, status),
                        new PageQuery(page, size))
                .map(e -> new SellerEntryJson(
                        e.entryNo(),
                        e.orderNo(),
                        e.bizNo(),
                        e.entryType(),
                        MoneyJson.of(e.sellerIncome()),
                        MoneyJson.of(e.commission()),
                        MoneyJson.of(e.otherFee()),
                        MoneyJson.of(e.sellerAmount()),
                        e.commissionRate(),
                        e.status(),
                        e.settleAt(),
                        e.billNo(),
                        e.createdAt()));
    }

    // ---- 结算单 ----

    @Operation(operationId = "sellerBills", summary = "商家结算单；status：CREATED 待付款 / PAID 已付款 / VOID 已作废")
    @GetMapping("/bills")
    PageResult<SellerBillJson> bills(
            @RequestParam(required = false) String sellerId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        Names names = new Names();
        return ops.bills(optionalId(sellerId), status, new PageQuery(page, size))
                .map(b -> json(b, names));
    }

    @Operation(
            operationId = "sellerBillCreate",
            summary = "立即为商家出账（到现在为止可结算的）；没有可付的 409 SETTLE_BILL_EMPTY。每月 1 日另有自动出账")
    @PostMapping("/{sellerId}/bills")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    SellerBillJson createBill(@PathVariable String sellerId, HttpServletRequest http) {
        long operator = operator(http);
        return json(
                write(() -> ops.createBill(id(sellerId), operator), b -> audit("create", b, null), http), new Names());
    }

    @Operation(
            operationId = "sellerBillPay",
            summary = "登记线下付款并记账；单里有订单被暂停时 409 SETTLE_BILL_ON_HOLD；中国站入驻商家只能转账，409 SETTLE_BILL_TRANSFER_ONLY")
    @PostMapping("/bills/{billNo}/pay")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    SellerBillJson payBill(@PathVariable String billNo, @RequestBody PayBillRequest req, HttpServletRequest http) {
        long operator = operator(http);
        return json(
                write(
                        () -> {
                            SellerSettlementApi.BillView b =
                                    ops.payBill(billNo, req.paidOn(), req.reference(), operator);
                            // 在事务里，抛出就回滚
                            if (!payMethods(new Names().modeOf(b.sellerId())).contains(RECORD)) {
                                throw new BizException(SettlementError.SETTLE_BILL_TRANSFER_ONLY);
                            }
                            return b;
                        },
                        b -> audit("pay", b, null),
                        http),
                new Names());
    }

    @Operation(
            operationId = "sellerBillTransfer",
            summary = "把结算单经渠道转给商家；PAYING 为转账中，稍后自动变为已付款；被拒时退回 CREATED 并给出 payoutError，可再试")
    @PostMapping("/bills/{billNo}/transfer")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    SellerBillJson transferBill(@PathVariable String billNo, HttpServletRequest http) {
        // 渠道调用不能放在事务里：先转账，再单独记审计
        SellerSettlementApi.BillView b = billPayouts.payBill(billNo, operator(http));
        write(() -> b, x -> audit("transfer", x, null), http);
        return json(b, new Names());
    }

    @Operation(operationId = "sellerPayout", summary = "商家的渠道收款账户与最近的转账、撤回")
    @GetMapping("/{sellerId}/payout")
    SellerPayoutJson payout(@PathVariable String sellerId, @RequestParam(defaultValue = "false") boolean refresh) {
        long id = id(sellerId);
        boolean available = payouts.available();
        SellerPayoutApi.SellerPayoutAccount a =
                (refresh && available ? payouts.refreshAccount(id) : payouts.account(id)).orElse(null);
        return new SellerPayoutJson(
                available,
                a == null ? null : a.provider(),
                a == null ? null : a.channelAccountId(),
                a == null ? "NONE" : a.status(),
                a == null ? List.of() : a.requirements(),
                a == null ? null : a.checkedAt(),
                payouts.transfers(id, 50).stream()
                        .map(SellerSettlementAdminController::json)
                        .toList());
    }

    @Operation(
            operationId = "sellerTransferRecover",
            summary = "从已转给商家的款里撤回一部分，理由必填；商家余额不足时 status 为 FAILED、failCode 为 INSUFFICIENT_BALANCE")
    @PostMapping("/bills/{billNo}/recover")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    SellerTransferJson recoverTransfer(
            @PathVariable String billNo, @RequestBody RecoverTransferRequest req, HttpServletRequest http) {
        String reason = reason(new SettlementReasonRequest(req.reason()));
        if (req.requestNo() == null || !req.requestNo().matches("[A-Za-z0-9-]{8,64}")) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        SellerPayoutApi.SellerTransferView t =
                payouts.reverse(billNo, req.requestNo(), money(req.amount()), operator(http));
        write(
                () -> t,
                x -> new AuditEntry(
                        "settlement:transfer:recover",
                        "SETTLE_BILL",
                        billNo,
                        x.sellerId(),
                        detail(
                                "transferNo", x.transferNo(),
                                "amount", x.amount().toPlainString(),
                                "status", x.status()),
                        reason),
                http);
        return json(t);
    }

    private static SellerTransferJson json(SellerPayoutApi.SellerTransferView t) {
        return new SellerTransferJson(
                t.transferNo(),
                t.kind(),
                t.billNo(),
                MoneyJson.of(t.amount()),
                t.status(),
                t.channelId(),
                t.failCode(),
                t.createdAt(),
                t.finishedAt());
    }

    @Operation(operationId = "sellerBillVoid", summary = "作废待付款的结算单，明细退回可结算")
    @PostMapping("/bills/{billNo}/void")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    SellerBillJson voidBill(
            @PathVariable String billNo, @RequestBody SettlementReasonRequest req, HttpServletRequest http) {
        long operator = operator(http);
        String reason = reason(req);
        return json(
                write(() -> ops.voidBill(billNo, reason, operator), b -> audit("void", b, reason), http), new Names());
    }

    // ---- 暂停 ----

    @Operation(operationId = "sellerHolds", summary = "正在暂停放款的订单：售后处理中自动解除；拒付败诉后须手动解除")
    @GetMapping("/holds")
    List<SellerHoldJson> holds(@RequestParam(required = false) String sellerId) {
        Names names = new Names();
        return ops.holds(optionalId(sellerId)).stream()
                .map(h -> new SellerHoldJson(
                        h.holdType(),
                        h.refNo(),
                        String.valueOf(h.sellerId()),
                        names.of(h.sellerId()),
                        h.orderNo(),
                        MoneyJson.of(h.amount()),
                        h.heldAt(),
                        h.lost()))
                .toList();
    }

    @Operation(operationId = "sellerHoldRelease", summary = "手动解除暂停，理由必填")
    @PostMapping("/holds/{holdType}/{refNo}/release")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    void releaseHold(
            @PathVariable String holdType,
            @PathVariable String refNo,
            @RequestBody SettlementReasonRequest req,
            HttpServletRequest http) {
        long operator = operator(http);
        String reason = reason(req);
        write(
                () -> {
                    ops.releaseHold(holdType, refNo, reason, operator);
                    return refNo;
                },
                r -> new AuditEntry(
                        "settlement:hold:release", "SETTLE_HOLD", r, null, detail("holdType", holdType), reason),
                http);
    }

    @Operation(operationId = "sellerDisputeCharge", summary = "败诉的拒付由商家承担：冲回货款并解除暂停，理由必填")
    @PostMapping("/holds/DISPUTE/{disputeNo}/charge")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    List<DisputeChargeJson> chargeDispute(
            @PathVariable String disputeNo, @RequestBody SettlementReasonRequest req, HttpServletRequest http) {
        long operator = operator(http);
        String reason = reason(req);
        return write(
                        () -> ops.chargeDispute(disputeNo, reason, operator),
                        r -> new AuditEntry(
                                "settlement:dispute:charge",
                                "SETTLE_HOLD",
                                disputeNo,
                                null,
                                detail(
                                        "charges",
                                        r.stream()
                                                .map(c -> c.sellerId() + ":" + c.orderNo() + ":"
                                                        + c.amount().toPlainString())
                                                .toList()),
                                reason),
                        http)
                .stream()
                .map(c -> new DisputeChargeJson(String.valueOf(c.sellerId()), c.orderNo(), MoneyJson.of(c.amount())))
                .toList();
    }

    // ---- 调账 ----

    @Operation(operationId = "sellerAdjustments", summary = "商家调账记录")
    @GetMapping("/adjustments")
    PageResult<SellerAdjustmentJson> adjustments(
            @RequestParam(required = false) String sellerId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        Names names = new Names();
        return ops.adjustments(optionalId(sellerId), new PageQuery(page, size)).map(a -> json(a, names));
    }

    @Operation(operationId = "sellerAdjustmentCreate", summary = "发起调账（正数补给商家，负数向商家收取），另一人复核后生效")
    @PostMapping("/{sellerId}/adjustments")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    SellerAdjustmentJson createAdjustment(
            @PathVariable String sellerId, @RequestBody CreateAdjustmentRequest req, HttpServletRequest http) {
        long operator = operator(http);
        long seller = merchants.getSeller(id(sellerId)).sellerId();
        Money amount = money(req.amount());
        return json(
                write(
                        () -> ops.createAdjustment(seller, amount, req.reason(), operator),
                        a -> audit("create", a),
                        http),
                new Names());
    }

    @Operation(operationId = "sellerAdjustmentReview", summary = "复核调账；复核人须与发起人不同（403 SETTLE_REVIEW_REQUIRED）")
    @PostMapping("/adjustments/{adjustmentNo}/review")
    @RequirePermission(Permissions.SETTLEMENT_SELLER)
    SellerAdjustmentJson reviewAdjustment(
            @PathVariable String adjustmentNo, @RequestBody ReviewAdjustmentRequest req, HttpServletRequest http) {
        long operator = operator(http);
        return json(
                write(
                        () -> ops.reviewAdjustment(adjustmentNo, req.approved(), operator),
                        a -> audit("review", a),
                        http),
                new Names());
    }

    // ---- 工具 ----

    private record AuditEntry(
            String action,
            String targetType,
            String targetId,
            Long sellerId,
            Map<String, Object> detail,
            String reason) {}

    /** 业务写入与审计同一事务。 */
    private <T> T write(Supplier<T> action, Function<T, AuditEntry> entry, HttpServletRequest http) {
        long operator = operator(http);
        String ip = http.getRemoteAddr();
        return tx.execute(s -> {
            T result = action.get();
            AuditEntry a = entry.apply(result);
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    a.sellerId(),
                    a.action(),
                    a.targetType(),
                    a.targetId(),
                    a.detail(),
                    a.reason(),
                    ip));
            return result;
        });
    }

    private static AuditEntry audit(String verb, SellerSettlementApi.BillView b, String reason) {
        return new AuditEntry(
                "settlement:bill:" + verb,
                "SETTLE_BILL",
                b.billNo(),
                b.sellerId(),
                detail(
                        "netAmount", b.netAmount().toPlainString(),
                        "entryCount", b.entryCount(),
                        "paidOn", String.valueOf(b.paidOn()),
                        "payReference", String.valueOf(b.payReference())),
                reason);
    }

    private static AuditEntry audit(String verb, OpsSettlementApi.AdjustmentView a) {
        return new AuditEntry(
                "settlement:adjustment:" + verb,
                "SETTLE_ADJUSTMENT",
                a.adjustmentNo(),
                a.sellerId(),
                detail("amount", a.amount().toPlainString(), "status", a.status()),
                // 审计的理由列比调账理由短
                a.reason().length() > 255 ? a.reason().substring(0, 255) : a.reason());
    }

    private static Map<String, Object> detail(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    /** 一次请求内缓存商家名；商家已不存在时显示空名。 */
    private final class Names {
        private final Map<Long, Optional<MerchantApi.SellerView>> cache = new HashMap<>();

        String of(long sellerId) {
            return seller(sellerId).map(MerchantApi.SellerView::name).orElse("");
        }

        /** 商家已删除时为空。 */
        CooperationMode modeOf(long sellerId) {
            return seller(sellerId).map(MerchantApi.SellerView::cooperationMode).orElse(null);
        }

        private Optional<MerchantApi.SellerView> seller(long sellerId) {
            return cache.computeIfAbsent(sellerId, id -> {
                try {
                    return Optional.of(merchants.getSeller(id));
                } catch (BizException e) {
                    return Optional.empty();
                }
            });
        }
    }

    private CommissionRuleJson json(OpsSettlementApi.CommissionRuleView r) {
        return new CommissionRuleJson(
                String.valueOf(r.id()),
                r.scopeType(),
                String.valueOf(r.scopeId()),
                r.rate(),
                MoneyJson.of(Money.of(r.minFee(), SiteContext.currency())),
                r.includeFreight(),
                r.version(),
                r.state(),
                r.effectiveFrom(),
                r.effectiveTo(),
                r.createdAt());
    }

    private static SellerBillJson json(SellerSettlementApi.BillView b, Names names) {
        return new SellerBillJson(
                b.billNo(),
                String.valueOf(b.sellerId()),
                names.of(b.sellerId()),
                b.source(),
                b.periodStart(),
                b.periodEnd(),
                b.entryCount(),
                MoneyJson.of(b.saleAmount()),
                MoneyJson.of(b.refundAmount()),
                MoneyJson.of(b.commission()),
                MoneyJson.of(b.otherFee()),
                MoneyJson.of(b.adjustment()),
                MoneyJson.of(b.netAmount()),
                b.status(),
                b.paidOn(),
                b.payReference(),
                b.closeReason(),
                b.heldOrders(),
                b.createdAt(),
                b.payoutError(),
                payMethods(names.modeOf(b.sellerId())));
    }

    /**
     * 中国站入驻商家的货款冻结在他自己的微信支付账户里，只能转账解冻，再登记线下付款就付了两次；联营商家没有渠道账户，只能线下付。
     */
    private static List<String> payMethods(CooperationMode mode) {
        if (!SiteContext.chinaSite()) {
            return List.of(TRANSFER, RECORD);
        }
        return List.of(mode == CooperationMode.MARKETPLACE ? TRANSFER : RECORD);
    }

    private static SellerAdjustmentJson json(OpsSettlementApi.AdjustmentView a, Names names) {
        return new SellerAdjustmentJson(
                a.adjustmentNo(),
                String.valueOf(a.sellerId()),
                names.of(a.sellerId()),
                MoneyJson.of(a.amount()),
                a.reason(),
                a.status(),
                String.valueOf(a.createdBy()),
                a.reviewedBy() == null ? null : String.valueOf(a.reviewedBy()),
                a.createdAt());
    }

    private static long operator(HttpServletRequest http) {
        return Auth.admin(http).accountId();
    }

    private static String reason(SettlementReasonRequest req) {
        String r = req == null || req.reason() == null ? "" : req.reason().strip();
        if (r.isEmpty() || r.length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "report.reasonRequired"));
        }
        return r;
    }

    private static Long optionalId(String v) {
        return v == null || v.isBlank() ? null : id(v);
    }

    private static long id(String v) {
        try {
            return Long.parseLong(v == null ? "" : v.strip());
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    /** 金额字符串；小数位超过币种精度时拒绝，不悄悄四舍五入。 */
    private static Money money(String v) {
        try {
            BigDecimal d = new BigDecimal(v == null ? "" : v.strip());
            if (d.stripTrailingZeros().scale() > SiteContext.currency().getDefaultFractionDigits()) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
            }
            return Money.of(d, SiteContext.currency());
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }
}
