package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.limit;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.optionalId;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.supply.api.PurchaseOrderBoardApi;
import com.yuanyuan.supply.api.PurchaseOrderBoardApi.BoardView;
import com.yuanyuan.supply.api.PurchaseOrderBoardApi.PoDetail;
import com.yuanyuan.supply.api.PurchaseOrderBoardApi.PoSummary;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.supply.ManualSupplyAdminController.SupMoney;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应链后台：采购单看板（平台 SPI 计划 S8 步骤 4，变更 platform-spi #392；只读，supply:read）。按状态分栏计数与三个积压指标、列表、详情
 * （状态流水、续传阶段、行、发货、关联工单）。收件信息只给掩码；明文只在「人工采购单」按单查看（supply:operate，记审计）。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply/purchase-orders")
class PurchaseOrderAdminController {

    private final PurchaseOrderBoardApi board;

    PurchaseOrderAdminController(PurchaseOrderBoardApi board) {
        this.board = board;
    }

    record SupPoBoard(
            Map<String, Long> counts,
            long pendingBacklog,
            long awaitingPaymentBacklog,
            long acceptedNotShipped24h,
            Instant generatedAt) {
        static SupPoBoard of(BoardView v) {
            return new SupPoBoard(
                    v.counts(),
                    v.pendingBacklog(),
                    v.awaitingPaymentBacklog(),
                    v.acceptedNotShipped24h(),
                    v.generatedAt());
        }
    }

    record SupPoSummary(
            String poNo,
            String deliveryNo,
            String orderNo,
            String supplierId,
            String supplierName,
            String providerCode,
            String connectionId,
            String status,
            String stage,
            SupMoney expectedTotal,
            SupMoney actualTotal,
            String shipToMasked,
            String rejectCode,
            String lastError,
            Instant promisedShipBy,
            Instant createdAt) {
        static SupPoSummary of(PoSummary s) {
            return new SupPoSummary(
                    s.poNo(),
                    s.deliveryNo(),
                    s.orderNo(),
                    String.valueOf(s.supplierId()),
                    s.supplierName(),
                    s.providerCode(),
                    s.connectionId(),
                    s.status(),
                    s.stage(),
                    SupMoney.of(s.expectedTotal()),
                    SupMoney.of(s.actualTotal()),
                    s.shipToMasked(),
                    s.rejectCode(),
                    s.lastError(),
                    s.promisedShipBy(),
                    s.createdAt());
        }
    }

    record SupPoLine(
            String itemId,
            String offerId,
            String extVariantId,
            int orderQty,
            int sourceQty,
            SupMoney expectedUnitCost,
            SupMoney actualUnitCost) {}

    record SupPoShipment(
            String trackingNo,
            String carrierCode,
            String carrierName,
            String status,
            Instant shippedAt,
            Instant deliveredAt) {}

    record SupPoCall(String operation, String outcome, String detail, Instant at) {}

    record SupPoException(String id, String type, String reasonCode, String status, Instant slaDueAt) {}

    record SupPoDetail(
            SupPoSummary summary,
            String fulfillmentNo,
            String bizCode,
            String extOrderId,
            int routeSeq,
            int attempt,
            Instant nextAttemptAt,
            String lastAction,
            Instant submittedAt,
            Instant acceptedAt,
            Instant shippedAt,
            Instant deliveredAt,
            Instant closedAt,
            List<SupPoLine> lines,
            List<SupPoShipment> shipments,
            List<SupPoCall> calls,
            List<SupPoException> exceptions) {
        static SupPoDetail of(PoDetail d) {
            return new SupPoDetail(
                    SupPoSummary.of(d.summary()),
                    d.fulfillmentNo(),
                    d.bizCode(),
                    d.extOrderId(),
                    d.routeSeq(),
                    d.attempt(),
                    d.nextAttemptAt(),
                    d.lastAction(),
                    d.submittedAt(),
                    d.acceptedAt(),
                    d.shippedAt(),
                    d.deliveredAt(),
                    d.closedAt(),
                    d.lines().stream()
                            .map(l -> new SupPoLine(
                                    String.valueOf(l.itemId()),
                                    String.valueOf(l.offerId()),
                                    l.extVariantId(),
                                    l.orderQty(),
                                    l.sourceQty(),
                                    SupMoney.of(l.expectedUnitCost()),
                                    SupMoney.of(l.actualUnitCost())))
                            .toList(),
                    d.shipments().stream()
                            .map(s -> new SupPoShipment(
                                    s.trackingNo(),
                                    s.carrierCode(),
                                    s.carrierName(),
                                    s.status(),
                                    s.shippedAt(),
                                    s.deliveredAt()))
                            .toList(),
                    d.calls().stream()
                            .map(c -> new SupPoCall(c.operation(), c.outcome(), c.detail(), c.at()))
                            .toList(),
                    d.exceptions().stream()
                            .map(e -> new SupPoException(
                                    String.valueOf(e.id()), e.type(), e.reasonCode(), e.status(), e.slaDueAt()))
                            .toList());
        }
    }

    @Operation(operationId = "supplyPoBoard", summary = "采购单看板：未终态八栏计数与积压指标")
    @GetMapping("/board")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    SupPoBoard board() {
        return SupPoBoard.of(board.board());
    }

    @Operation(operationId = "supplyPurchaseOrders", summary = "采购单列表（状态、供应商、单号筛选；收件人掩码）")
    @GetMapping
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupPoSummary> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String supplierId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "100") int limit) {
        return board.list(status, optionalId(supplierId), keyword, limit(limit, 200)).stream()
                .map(SupPoSummary::of)
                .toList();
    }

    @Operation(operationId = "supplyPurchaseOrder", summary = "采购单详情（状态流水、续传阶段、行、发货、关联工单；收件人掩码）")
    @GetMapping("/{poNo}")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    SupPoDetail detail(@PathVariable String poNo) {
        return SupPoDetail.of(board.detail(poNo));
    }
}
