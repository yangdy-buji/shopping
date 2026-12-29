package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.invoice.api.InvoiceError;
import com.yuanyuan.invoice.api.InvoiceStatus;
import com.yuanyuan.invoice.api.SellerInvoiceApi;
import com.yuanyuan.invoice.api.SellerInvoiceApi.IssuedSellerInvoice;
import com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceTask;
import com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceTitle;
import com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceView;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.web.seller.SellerOnboardingController.DocumentUploadRequest;
import com.yuanyuan.web.seller.SellerOnboardingController.DocumentUploadTicket;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 中国站入驻商家给买家开票（iteration-5 #1073）：看买家的开票申请，在自己的开票系统开好后登记号码并上传 PDF；退款后登记红字发票。
 * 抬头是买家信息，不进审计。
 */
@Tag(name = "seller-invoice")
@RestController
@RequestMapping("/api/seller/v1/invoices")
@RequirePermission(SellerPermissions.SETTLEMENT)
class SellerInvoiceController {

    private static final Duration TTL = Duration.ofMinutes(10);
    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final String PDF = "application/pdf";

    private final SellerInvoiceApi invoices;
    private final ObjectProvider<ObjectStorage> storage;
    private final SellerAudit audit;
    private final TransactionTemplate tx;

    SellerInvoiceController(
            SellerInvoiceApi invoices,
            ObjectProvider<ObjectStorage> storage,
            SellerAudit audit,
            TransactionTemplate tx) {
        this.invoices = invoices;
        this.storage = storage;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * @param status ISSUING 等商家开票 / RED_MANUAL 等商家红冲 / PENDING 等买家确认收货 / ISSUED 已开具 / CANCELED 无需开票
     * @param task 现在要做的；没有为空
     * @param issued 当前有效的发票；没有为空
     */
    record SellerInvoiceJson(
            String orderNo,
            InvoiceStatus status,
            SellerInvoiceTitle title,
            @Schema(nullable = true) SellerInvoiceTaskJson task,
            @Schema(nullable = true) SellerIssuedInvoiceJson issued,
            Instant requestedAt) {}

    /** @param red true 要红冲已开的那张 */
    record SellerInvoiceTaskJson(
            String recordNo, boolean red, SellerMoneyJson amount, List<SellerInvoiceLineJson> lines) {}

    record SellerInvoiceLineJson(String name, String quantity, SellerMoneyJson amount) {}

    record SellerIssuedInvoiceJson(
            String recordNo, String invoiceNo, SellerMoneyJson amount, String fileUrl, Instant issuedAt) {}

    /** @param fileKey 上传接口给的键 */
    record IssueSellerInvoiceRequest(String invoiceNo, String fileKey) {}

    record RedSellerInvoiceRequest(String redInvoiceNo) {}

    @Operation(operationId = "sellerInvoices", summary = "买家的开票申请；todo=true 只看等我处理的")
    @GetMapping
    PageResult<SellerInvoiceJson> list(
            @RequestParam(defaultValue = "false") boolean todo,
            @RequestParam(required = false) String orderNo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        PageResult<SellerInvoiceView> r =
                invoices.list(SellerSessions.current(http).sellerId(), todo, orderNo, new PageQuery(page, size));
        return new PageResult<>(
                r.items().stream().map(SellerInvoiceController::json).toList(), r.total(), r.page(), r.size());
    }

    @Operation(operationId = "sellerInvoiceUpload", summary = "发票 PDF 的直传地址，10 MB 以内")
    @PostMapping("/files")
    DocumentUploadTicket upload(@RequestBody DocumentUploadRequest req, HttpServletRequest http) {
        Long length = req.contentLength();
        ObjectStorage st = storage.getIfAvailable();
        if (!PDF.equals(req.contentType()) || length == null || length <= 0 || length > MAX_BYTES) {
            throw new BizException(InvoiceError.INVOICE_FILE_INVALID);
        }
        if (st == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String key = SellerInvoiceApi.filePrefix(SellerSessions.current(http).sellerId())
                + UUID.randomUUID().toString().replace("-", "")
                + ".pdf";
        return new DocumentUploadTicket(
                key,
                st.presignPut(key, PDF, length, TTL).url(),
                Map.of("Content-Type", PDF, "Content-Length", String.valueOf(length)));
    }

    @Operation(operationId = "sellerInvoiceIssue", summary = "登记已开具的发票；对已登记的再提交即更正号码与文件")
    @PostMapping("/{recordNo}/issue")
    SellerInvoiceJson issue(
            @PathVariable String recordNo, @RequestBody IssueSellerInvoiceRequest req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        return audited(
                http,
                "seller:invoice:issue",
                recordNo,
                () -> invoices.issue(me.sellerId(), recordNo, req.invoiceNo(), req.fileKey(), me.staffId()));
    }

    @Operation(operationId = "sellerInvoiceRed", summary = "登记红字发票；还有应开金额时随即给出新的待开发票")
    @PostMapping("/{recordNo}/red")
    SellerInvoiceJson red(
            @PathVariable String recordNo, @RequestBody RedSellerInvoiceRequest req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        return audited(
                http,
                "seller:invoice:red",
                recordNo,
                () -> invoices.confirmRed(me.sellerId(), recordNo, req.redInvoiceNo(), me.staffId()));
    }

    private SellerInvoiceJson audited(
            HttpServletRequest http, String action, String recordNo, Supplier<SellerInvoiceView> write) {
        return json(tx.execute(st -> {
            SellerInvoiceView v = write.get();
            audit.record(http, action, "INVOICE", recordNo, Map.of("orderNo", v.orderNo()));
            return v;
        }));
    }

    private static SellerInvoiceJson json(SellerInvoiceView v) {
        SellerInvoiceTask t = v.task();
        IssuedSellerInvoice i = v.issued();
        return new SellerInvoiceJson(
                v.orderNo(),
                v.status(),
                v.title(),
                t == null
                        ? null
                        : new SellerInvoiceTaskJson(
                                t.recordNo(),
                                t.red(),
                                SellerMoneyJson.of(t.amount()),
                                t.lines().stream()
                                        .map(l -> new SellerInvoiceLineJson(
                                                l.name(),
                                                l.quantity()
                                                        .stripTrailingZeros()
                                                        .toPlainString(),
                                                SellerMoneyJson.of(l.amount())))
                                        .toList()),
                i == null
                        ? null
                        : new SellerIssuedInvoiceJson(
                                i.recordNo(), i.invoiceNo(), SellerMoneyJson.of(i.amount()), i.fileUrl(), i.issuedAt()),
                v.requestedAt());
    }
}
