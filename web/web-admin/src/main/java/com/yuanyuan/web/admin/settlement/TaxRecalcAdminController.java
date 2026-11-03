package com.yuanyuan.web.admin.settlement;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.trade.api.TaxRecalcQueryApi;
import com.yuanyuan.trade.api.TaxRecalcQueryApi.TaxRecalcQuery;
import com.yuanyuan.trade.api.TaxRecalcQueryApi.TaxRecalcView;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 资金与结算 · 税务补算差异（决定 #2：降级估算税的订单在 Stripe Tax 可用时重算，记录差异供对账；变更 #101）。
 * 只读，权限点 settlement:read（与账本查询同一权限）；读操作不写审计。
 */
@Tag(name = "admin-settlement-tax-recalc")
@RestController
@RequestMapping("/api/admin/v1/settlement/tax-recalc")
@RequirePermission(Permissions.SETTLEMENT_READ)
class TaxRecalcAdminController {

    private static final Set<String> STATUSES = Set.of("PENDING", "QUOTED", "COMMITTED");

    private final TaxRecalcQueryApi recalc;

    TaxRecalcAdminController(TaxRecalcQueryApi recalc) {
        this.recalc = recalc;
    }

    record MoneyJson(String amount, String currency) {
        static MoneyJson of(Money m) {
            return m == null
                    ? null
                    : new MoneyJson(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record TaxRecalcRow(
            String orderNo,
            String parentOrderNo,
            String shipToState,
            String status,
            MoneyJson estimatedTax,
            MoneyJson estimatedRegulatoryFee,
            MoneyJson engineTax,
            MoneyJson engineRegulatoryFee,
            MoneyJson difference,
            String calculationId,
            int attempts,
            String lastError,
            Instant paidAt,
            Instant quotedAt,
            Instant committedAt) {}

    record TaxRecalcSummaryJson(
            long count,
            long pending,
            long recalculated,
            MoneyJson estimatedTotal,
            MoneyJson engineTotal,
            MoneyJson differenceTotal) {}

    @Operation(summary = "补算记录（status：PENDING 等 Stripe Tax 可用 / QUOTED 已重算待提交 / COMMITTED 已提交；orderNo 可为子单或父单号）")
    @GetMapping
    PageResult<TaxRecalcRow> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String paidFrom,
            @RequestParam(required = false) String paidTo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return recalc.list(query(status, orderNo, state, paidFrom, paidTo, new PageQuery(page, size)))
                .map(TaxRecalcAdminController::row);
    }

    @Operation(summary = "按同一条件汇总：笔数、待补算笔数、已重算笔数与已重算行的估算 / 重算 / 差异合计（差异正数为少收、平台承担）")
    @GetMapping("/summary")
    TaxRecalcSummaryJson summary(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String paidFrom,
            @RequestParam(required = false) String paidTo) {
        TaxRecalcQueryApi.TaxRecalcSummary s =
                recalc.summary(query(status, orderNo, state, paidFrom, paidTo, new PageQuery(1, 1)));
        return new TaxRecalcSummaryJson(
                s.count(),
                s.pending(),
                s.recalculated(),
                MoneyJson.of(s.estimatedTotal()),
                MoneyJson.of(s.engineTotal()),
                MoneyJson.of(s.differenceTotal()));
    }

    private static TaxRecalcQuery query(
            String status, String orderNo, String state, String paidFrom, String paidTo, PageQuery page) {
        if (status != null && !status.isBlank() && !STATUSES.contains(status)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.statusMustBePENDINGQUOTED"));
        }
        return new TaxRecalcQuery(
                blank(status),
                blank(orderNo),
                state == null || state.isBlank() ? null : state.toUpperCase(),
                instant(paidFrom),
                instant(paidTo),
                page);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static Instant instant(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private static TaxRecalcRow row(TaxRecalcView v) {
        return new TaxRecalcRow(
                v.orderNo(),
                v.parentOrderNo(),
                v.shipToState(),
                v.status(),
                MoneyJson.of(v.estimatedTax()),
                MoneyJson.of(v.estimatedRegulatoryFee()),
                MoneyJson.of(v.engineTax()),
                MoneyJson.of(v.engineRegulatoryFee()),
                MoneyJson.of(v.difference()),
                v.calculationId(),
                v.attempts(),
                v.lastError(),
                v.paidAt(),
                v.quotedAt(),
                v.committedAt());
    }
}
