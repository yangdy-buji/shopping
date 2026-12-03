package com.yuanyuan.web.admin.invoice;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.invoice.api.InvoiceAdminApi;
import com.yuanyuan.invoice.api.InvoiceStatus;
import com.yuanyuan.invoice.api.InvoiceView;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 电子发票处理（中国站 C3-4c，变更 cn-#39）：列出申请（缺省待人工的 FAILED）、失败重试、服务商不支持红冲时回填红票号码。抬头与税号掩码。
 * 权限复用订单查看 trade:order:read 与订单操作 trade:order:operate；重试与回填记审计。页面随 C4-2，之前按 runbook 调接口。
 */
@Tag(name = "admin-invoice")
@RestController
@RequestMapping("/api/admin/v1/invoices")
class InvoiceAdminController {

    private final InvoiceAdminApi invoices;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    InvoiceAdminController(InvoiceAdminApi invoices, AuditApi audit, TransactionTemplate tx) {
        this.invoices = invoices;
        this.audit = audit;
        this.tx = tx;
    }

    record ManualRedRequest(String redInvoiceNo) {}

    @Operation(
            summary = "开票申请（status：PENDING / ISSUING / ISSUED / RED_MANUAL / FAILED / CANCELED，缺省 FAILED；ALL = 全部；"
                    + "orderNo 只查该子单），最近更新的在前，最多 200 条")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    @GetMapping
    List<InvoiceView> list(
            @RequestParam(defaultValue = "FAILED") String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(defaultValue = "50") int limit) {
        return invoices.list(status(status), orderNo, limit);
    }

    @Operation(summary = "子单的开票申请与全部开票记录")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    @GetMapping("/{orderNo}")
    InvoiceView get(@PathVariable String orderNo) {
        return invoices.get(orderNo);
    }

    @Operation(summary = "重试待人工（FAILED）的申请：查询超时的继续查询，其他按当前应开金额重新提交（先配好税码 / 修好服务商配置）")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    @PostMapping("/{orderNo}/retry")
    InvoiceView retry(@PathVariable String orderNo, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        InvoiceView v = invoices.retry(orderNo, op);
        audited(http, op, "invoice:retry", orderNo, Map.of("status", v.status().name()));
        return v;
    }

    @Operation(summary = "回填人工红冲：服务商不支持红冲（RED_MANUAL）时，在服务商后台红冲后填红票号码；之后按剩余金额重开")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    @PostMapping("/records/{recordNo}/manual-red")
    InvoiceView manualRed(@PathVariable String recordNo, @RequestBody ManualRedRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        InvoiceView v = invoices.confirmManualRed(recordNo, req == null ? null : req.redInvoiceNo(), op);
        audited(http, op, "invoice:manual-red", recordNo, Map.of("orderNo", v.orderNo()));
        return v;
    }

    private void audited(HttpServletRequest http, long op, String action, String target, Map<String, Object> detail) {
        tx.executeWithoutResult(s -> audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                op,
                MerchantApi.SELF_SELLER_ID,
                action,
                "INVOICE",
                target,
                detail,
                null,
                http.getRemoteAddr())));
    }

    private static InvoiceStatus status(String raw) {
        String st = raw == null ? "" : raw.strip();
        if ("ALL".equals(st)) {
            return null;
        }
        try {
            return InvoiceStatus.valueOf(st);
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.unknownStatus"));
        }
    }
}
