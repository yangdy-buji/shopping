package com.yuanyuan.web.seller;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.settlement.api.SellerSettlementApi;
import com.yuanyuan.settlement.api.SellerSettlementApi.BalanceView;
import com.yuanyuan.settlement.api.SellerSettlementApi.BillView;
import com.yuanyuan.settlement.api.SellerSettlementApi.EntryFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 商家看自己的货款与结算单，只读（变更 iteration-5 #1066）。 */
@Tag(name = "seller-settlement")
@RestController
@RequestMapping("/api/seller/v1/settlement")
@RequirePermission(SellerPermissions.SETTLEMENT)
class SellerSettlementController {

    private final SellerSettlementApi settlement;

    SellerSettlementController(SellerSettlementApi settlement) {
        this.settlement = settlement;
    }

    /**
     * @param pending 未到结算日
     * @param held 售后或拒付处理中，暂停结算
     * @param due 已到结算日，等下次出账
     * @param billed 已出账未付款
     * @param settled 已付款
     */
    record SellerBalanceJson(
            SellerMoneyJson pending,
            SellerMoneyJson held,
            SellerMoneyJson due,
            SellerMoneyJson billed,
            SellerMoneyJson settled) {}

    /** @param commissionRate 0.05 = 5% */
    record SellerEntryJson(
            String entryNo,
            String orderNo,
            String bizNo,
            String type,
            SellerMoneyJson income,
            SellerMoneyJson commission,
            SellerMoneyJson otherFee,
            SellerMoneyJson amount,
            String commissionRate,
            String status,
            Instant settleAt,
            String billNo,
            Instant createdAt) {}

    record SellerBillJson(
            String billNo,
            LocalDate periodStart,
            LocalDate periodEnd,
            int entryCount,
            SellerMoneyJson saleAmount,
            SellerMoneyJson refundAmount,
            SellerMoneyJson commission,
            SellerMoneyJson otherFee,
            SellerMoneyJson adjustment,
            SellerMoneyJson netAmount,
            String status,
            LocalDate paidOn,
            String payReference,
            int heldOrders,
            Instant createdAt) {}

    record SellerHoldJson(String type, String refNo, String orderNo, SellerMoneyJson amount, Instant heldAt) {}

    @Operation(operationId = "sellerBalance", summary = "货款汇总")
    @GetMapping("/balance")
    SellerBalanceJson balance(HttpServletRequest http) {
        BalanceView b = settlement.balance(SellerSessions.current(http).sellerId());
        return new SellerBalanceJson(
                SellerMoneyJson.of(b.pending()),
                SellerMoneyJson.of(b.held()),
                SellerMoneyJson.of(b.due()),
                SellerMoneyJson.of(b.billed()),
                SellerMoneyJson.of(b.settled()));
    }

    @Operation(operationId = "sellerEntries", summary = "每笔订单、退款的清分明细")
    @GetMapping("/entries")
    PageResult<SellerEntryJson> entries(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String billNo,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        return settlement
                .entries(
                        SellerSessions.current(http).sellerId(),
                        new EntryFilter(orderNo, billNo, status),
                        new PageQuery(page, size))
                .map(e -> new SellerEntryJson(
                        e.entryNo(),
                        e.orderNo(),
                        e.bizNo(),
                        e.entryType(),
                        SellerMoneyJson.of(e.sellerIncome()),
                        SellerMoneyJson.of(e.commission()),
                        SellerMoneyJson.of(e.otherFee()),
                        SellerMoneyJson.of(e.sellerAmount()),
                        SellerOfferController.plain(e.commissionRate()),
                        e.status(),
                        e.settleAt(),
                        e.billNo(),
                        e.createdAt()));
    }

    @Operation(operationId = "sellerBills", summary = "月度结算单")
    @GetMapping("/bills")
    PageResult<SellerBillJson> bills(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        return settlement
                .bills(SellerSessions.current(http).sellerId(), status, new PageQuery(page, size))
                .map(SellerSettlementController::json);
    }

    @Operation(operationId = "sellerBill", summary = "一张结算单；明细按 billNo 查清分明细")
    @GetMapping("/bills/{billNo}")
    SellerBillJson bill(@PathVariable String billNo, HttpServletRequest http) {
        return json(settlement.bill(SellerSessions.current(http).sellerId(), billNo));
    }

    @Operation(operationId = "sellerHolds", summary = "暂停结算的订单与原因")
    @GetMapping("/holds")
    List<SellerHoldJson> holds(HttpServletRequest http) {
        return settlement.holds(SellerSessions.current(http).sellerId()).stream()
                .map(h -> new SellerHoldJson(
                        h.holdType(), h.refNo(), h.orderNo(), SellerMoneyJson.of(h.amount()), h.heldAt()))
                .toList();
    }

    private static SellerBillJson json(BillView b) {
        return new SellerBillJson(
                b.billNo(),
                b.periodStart(),
                b.periodEnd(),
                b.entryCount(),
                SellerMoneyJson.of(b.saleAmount()),
                SellerMoneyJson.of(b.refundAmount()),
                SellerMoneyJson.of(b.commission()),
                SellerMoneyJson.of(b.otherFee()),
                SellerMoneyJson.of(b.adjustment()),
                SellerMoneyJson.of(b.netAmount()),
                b.status(),
                b.paidOn(),
                b.payReference(),
                b.heldOrders(),
                b.createdAt());
    }
}
