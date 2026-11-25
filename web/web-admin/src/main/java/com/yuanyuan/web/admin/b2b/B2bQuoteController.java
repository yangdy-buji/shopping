package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.bodyId;

import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.BuyerQuoteApi.QuotePdf;
import com.yuanyuan.b2b.api.QuoteAdminApi;
import com.yuanyuan.b2b.api.QuoteAdminApi.CreateQuoteCommand;
import com.yuanyuan.b2b.api.QuoteAdminApi.UpdateQuoteCommand;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bQuote;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bQuoteSaveRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bVersionRequest;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** B2B 报价（商机详情页）。权限与可见范围同商机；写操作走 Idempotency-Key 与同事务审计，金额由后端算。 */
@Tag(name = "admin-b2b-quote")
@RestController
@RequestMapping("/api/admin/v1/b2b/opportunities/{no}/quotes")
class B2bQuoteController {

    private static final String TARGET = "b2b_quote";

    private final QuoteAdminApi quotes;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bQuoteController(QuoteAdminApi quotes, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.quotes = quotes;
        this.idempotency = idempotency;
        this.support = support;
    }

    /** 幂等记录里只放报价号，内容重新取。 */
    record B2bQuoteKey(String quoteNo) {}

    @Operation(operationId = "b2bQuotes", summary = "这条商机（含并进来的）的报价，新版本在前")
    @GetMapping
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    List<B2bQuote> list(@PathVariable String no, HttpServletRequest http) {
        return quotes.list(no, support.viewer(http)).stream().map(B2bQuote::of).toList();
    }

    @Operation(operationId = "b2bCreateQuote", summary = "建报价草稿（同一商机最多一份草稿；新版本号自动加一）")
    @PostMapping
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bQuote create(
            @PathVariable String no,
            @Valid @RequestBody B2bQuoteSaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        CreateQuoteCommand cmd = new CreateQuoteCommand(
                no,
                req.contactId() == null || req.contactId().isBlank() ? null : (Long) bodyId(req.contactId()),
                req.toApi());
        B2bQuoteKey key = idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.quote.create",
                idempotencyKey,
                Map.of("no", no, "body", req),
                B2bQuoteKey.class,
                () -> new B2bQuoteKey(support.<String>audited(
                        http,
                        "b2b:quote:create",
                        TARGET,
                        r -> r,
                        Map.of("opportunityNo", no),
                        () -> quotes.create(cmd, viewer))));
        return B2bQuote.of(quotes.get(no, key.quoteNo(), viewer));
    }

    @Operation(
            operationId = "b2bUpdateQuote",
            summary = "改报价草稿（整体替换，可换 contactId；version 乐观锁；已发送 409 B2B_QUOTE_LOCKED）")
    @PutMapping("/{quoteNo}")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bQuote update(
            @PathVariable String no,
            @PathVariable String quoteNo,
            @Valid @RequestBody B2bQuoteSaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        if (req.version() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        UpdateQuoteCommand cmd = new UpdateQuoteCommand(
                no,
                quoteNo,
                req.version(),
                req.contactId() == null || req.contactId().isBlank() ? null : (Long) bodyId(req.contactId()),
                req.toApi());
        idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.quote.update",
                idempotencyKey,
                Map.of("no", no, "quoteNo", quoteNo, "body", req),
                B2bQuoteKey.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:quote:update",
                            TARGET,
                            quoteNo,
                            Map.of("opportunityNo", no, "version", req.version()),
                            () -> quotes.update(cmd, viewer));
                    return new B2bQuoteKey(quoteNo);
                });
        return B2bQuote.of(quotes.get(no, quoteNo, viewer));
    }

    @Operation(operationId = "b2bDeleteQuote", summary = "删报价草稿（只删草稿；version 乐观锁；已发送 409 B2B_QUOTE_LOCKED）")
    @DeleteMapping("/{quoteNo}")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    void delete(
            @PathVariable String no, @PathVariable String quoteNo, @RequestParam int version, HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        support.audited(
                http,
                "b2b:quote:delete",
                TARGET,
                quoteNo,
                Map.of("opportunityNo", no, "version", version),
                () -> quotes.deleteDraft(no, quoteNo, version, viewer));
    }

    @Operation(
            operationId = "b2bSendQuote",
            summary = "发送给买家并锁定（商机在“已报价”之前的置“已报价”；缺内容 422 B2B_QUOTE_INCOMPLETE，details.fields）")
    @PostMapping("/{quoteNo}/send")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bQuote send(
            @PathVariable String no,
            @PathVariable String quoteNo,
            @Valid @RequestBody B2bVersionRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.quote.send",
                idempotencyKey,
                Map.of("no", no, "quoteNo", quoteNo, "body", req),
                B2bQuoteKey.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:quote:send",
                            TARGET,
                            quoteNo,
                            Map.of("opportunityNo", no, "version", req.version()),
                            () -> quotes.send(no, quoteNo, req.version(), viewer));
                    return new B2bQuoteKey(quoteNo);
                });
        return B2bQuote.of(quotes.get(no, quoteNo, viewer));
    }

    @Operation(operationId = "b2bQuotePdf", summary = "报价单 PDF（草稿带“草稿”字样，发送后即买家看到的那份）")
    @ApiResponse(
            responseCode = "200",
            content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")))
    @GetMapping("/{quoteNo}/pdf")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    ResponseEntity<byte[]> pdf(@PathVariable String no, @PathVariable String quoteNo, HttpServletRequest http) {
        QuotePdf pdf = quotes.pdf(no, quoteNo, support.viewer(http));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline()
                                .filename(pdf.fileName(), StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(pdf.bytes());
    }
}
