package com.yuanyuan.web.admin.payment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.payment.api.PaymentShippingApi;
import com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 小程序发货信息上传（中国站 C3-3d，变更 cn-#36）：列出上传记录（默认失败的）与失败行重新上传。后台页面随 C4-2；之前按 runbook 调接口。
 * 列表权限 payment:read，重试与退款异常同一权限点 payment:refund:exception（渠道侧异常处理，不动资金），重试记审计。
 */
@Tag(name = "admin-payment-shipping-upload")
@RestController
@RequestMapping("/api/admin/v1/payment/shipping-uploads")
class ShippingUploadAdminController {

    private static final Set<String> STATUSES = Set.of("PENDING", "UPLOADED", "FAILED");

    private final PaymentShippingApi shipping;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ShippingUploadAdminController(PaymentShippingApi shipping, AuditApi audit, TransactionTemplate tx) {
        this.shipping = shipping;
        this.audit = audit;
        this.tx = tx;
    }

    @Operation(summary = "小程序发货信息上传记录（status：PENDING / UPLOADED / FAILED，缺省 FAILED；ALL = 全部），新的在前，最多 200 条")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping
    List<ShippingUploadView> listShippingUploads(
            @RequestParam(defaultValue = "FAILED") String status, @RequestParam(defaultValue = "50") int limit) {
        String st = status == null ? "" : status.trim();
        if (!"ALL".equals(st) && !STATUSES.contains(st)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.unknownStatus"));
        }
        return shipping.listShippingUploads("ALL".equals(st) ? null : st, limit);
    }

    @Operation(summary = "失败的发货信息上传重新上传（修好快递编码映射 / 小程序配置后使用）")
    @RequirePermission(Permissions.PAYMENT_REFUND_EXCEPTION)
    @PostMapping("/{txnNo}/retry")
    ShippingUploadView retryShippingUpload(@PathVariable String txnNo, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        ShippingUploadView v = shipping.retryShippingUpload(txnNo, op);
        tx.executeWithoutResult(s -> audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                op,
                MerchantApi.SELF_SELLER_ID,
                "payment:shipping-upload:retry",
                "PAY_SHIPPING_UPLOAD",
                txnNo,
                Map.of("parentOrderNo", v.parentOrderNo(), "lastCode", String.valueOf(v.lastCode())),
                null,
                http.getRemoteAddr())));
        return v;
    }
}
