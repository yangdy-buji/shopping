package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.bodyId;
import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.AttachmentApi;
import com.yuanyuan.b2b.api.AttachmentApi.AttachmentContent;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.OpportunityAdminApi.ExportRow;
import com.yuanyuan.b2b.api.OpportunityAdminApi.ManualInquiryCommand;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityQuery;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityRow;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.csv.Csv;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.ExportLimits;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bContactReveal;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bFollowUpRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bMergeRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bNoteRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bOpportunityAck;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bOpportunityCreateRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bOpportunityCreated;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bOpportunityDetail;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bOpportunityExportRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bOpportunityItem;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bReopenRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bRevealRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bStatusRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bTransferRequest;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * B2B 商机（页面「B2B → 商机」）。权限 b2b:opportunity 或 b2b:opportunity-lead；可见范围与可用动作由 b2b 模块判（OpportunityActionPolicy）。
 * 写操作走 Idempotency-Key 与同事务审计，只回商机号：入口幂等会把响应存 24 小时，详情里有买家写的文字，不能存。
 */
@Tag(name = "admin-b2b-opportunity")
@RestController
@RequestMapping("/api/admin/v1/b2b")
class B2bOpportunityController {

    private static final String TARGET = "b2b_opportunity";

    private final OpportunityAdminApi opportunities;
    private final AttachmentApi attachments;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;
    private final ExportLimits limits;

    B2bOpportunityController(
            OpportunityAdminApi opportunities,
            AttachmentApi attachments,
            AdminIdempotency idempotency,
            B2bAdminSupport support,
            ExportLimits limits) {
        this.limits = limits;
        this.opportunities = opportunities;
        this.attachments = attachments;
        this.idempotency = idempotency;
        this.support = support;
    }

    // ------------------------------------------------------------ 查询

    @Operation(operationId = "b2bOpportunities", summary = "商机列表（业务员看自己负责的与未分派的，主管看全部；默认不含已被合并的）")
    @GetMapping("/opportunities")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    PageResult<B2bOpportunityItem> list(
            @RequestParam(required = false) Set<OpportunityStatus> statuses,
            @RequestParam(required = false) OpportunityQueue queue,
            @RequestParam(required = false) String ownerId,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(defaultValue = "false") boolean unassigned,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String market,
            @RequestParam(required = false) InquirySource source,
            @RequestParam(required = false) InquiryType type,
            @RequestParam(defaultValue = "false") boolean followDue,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "false") boolean includeMerged,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        OpportunityQuery q = query(
                viewer,
                statuses,
                queue,
                ownerId,
                mine,
                unassigned,
                categoryId,
                market,
                source,
                type,
                followDue,
                keyword,
                includeMerged);
        return opportunities.search(q, viewer, new PageQuery(page, size)).map(B2bOpportunityItem::of);
    }

    @Operation(operationId = "b2bOpportunity", summary = "商机详情：需求、联系人（掩码）、时间线、报价、可用动作")
    @GetMapping("/opportunities/{no}")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bOpportunityDetail get(@PathVariable String no, HttpServletRequest http) {
        return B2bOpportunityDetail.of(opportunities.get(no, support.viewer(http)));
    }

    @Operation(
            operationId = "b2bOpportunitiesCsv",
            summary = "导出商机 CSV（筛选与范围同列表，行数上限可配置、缺省 10000；联系方式掩码，要明文用 POST /opportunities/export）")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    @GetMapping("/opportunities.csv")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    ResponseEntity<byte[]> csv(
            @RequestParam(required = false) Set<OpportunityStatus> statuses,
            @RequestParam(required = false) OpportunityQueue queue,
            @RequestParam(required = false) String ownerId,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(defaultValue = "false") boolean unassigned,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String market,
            @RequestParam(required = false) InquirySource source,
            @RequestParam(required = false) InquiryType type,
            @RequestParam(defaultValue = "false") boolean followDue,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "false") boolean includeMerged,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        OpportunityQuery q = query(
                viewer,
                statuses,
                queue,
                ownerId,
                mine,
                unassigned,
                categoryId,
                market,
                source,
                type,
                followDue,
                keyword,
                includeMerged);
        return export(http, viewer, q, false, null);
    }

    @Operation(
            operationId = "b2bExportOpportunities",
            summary = "导出商机 CSV，含联系方式明文（须有 b2b:contact；理由必填，审计 b2b:contact:export；行数上限可配置、缺省 10000）")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    @PostMapping("/opportunities/export")
    @RequirePermission(Permissions.B2B_CONTACT)
    ResponseEntity<byte[]> export(@Valid @RequestBody B2bOpportunityExportRequest req, HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        OpportunityQuery q = query(
                viewer,
                req.statuses(),
                req.queue(),
                req.ownerId(),
                Boolean.TRUE.equals(req.mine()),
                Boolean.TRUE.equals(req.unassigned()),
                req.categoryId(),
                req.market(),
                req.source(),
                req.type(),
                Boolean.TRUE.equals(req.followDue()),
                req.keyword(),
                Boolean.TRUE.equals(req.includeMerged()));
        return export(http, viewer, q, true, B2bAdminSupport.reason(req.reason()));
    }

    /** 读与审计同一事务：审计写不进就不给。 */
    private ResponseEntity<byte[]> export(
            HttpServletRequest http, B2bViewer viewer, OpportunityQuery q, boolean plainContact, String reason) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("statuses", q.statuses().stream().map(Enum::name).sorted().toList());
        detail.put("plainContact", plainContact);
        String content = support.audited(
                http,
                plainContact ? "b2b:contact:export" : "b2b:opportunity:export",
                TARGET,
                r -> "EXPORT",
                detail,
                reason,
                () -> {
                    List<ExportRow> rows = opportunities.export(q, viewer, limits.maxRows(), plainContact);
                    String csv = csv(rows);
                    detail.put("rows", rows.size());
                    detail.put("sha256", Csv.sha256(csv));
                    return csv;
                });
        String filename = "b2b-opportunities-"
                + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                        .withZone(ZoneOffset.UTC)
                        .format(Instant.now())
                + ".csv";
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header("X-Content-SHA256", Csv.sha256(content))
                .body(content.getBytes(StandardCharsets.UTF_8));
    }

    private static OpportunityQuery query(
            B2bViewer viewer,
            Set<OpportunityStatus> statuses,
            OpportunityQueue queue,
            String ownerId,
            boolean mine,
            boolean unassigned,
            String categoryId,
            String market,
            InquirySource source,
            InquiryType type,
            boolean followDue,
            String keyword,
            boolean includeMerged) {
        return new OpportunityQuery(
                statuses,
                queue,
                mine ? (Long) viewer.staffId() : blank(ownerId) ? null : (Long) bodyId(ownerId),
                unassigned && !mine,
                blank(categoryId) ? null : (Long) bodyId(categoryId),
                market,
                source,
                type,
                followDue,
                keyword,
                includeMerged);
    }

    static String csv(List<ExportRow> rows) {
        Csv csv = new Csv()
                .header(
                        "opportunity_no",
                        "status",
                        "queue",
                        "type",
                        "source",
                        "company",
                        "market",
                        "owner",
                        "products",
                        "contact_name",
                        "contact_email",
                        "contact_phone",
                        "inquiries",
                        "next_follow_at",
                        "close_reason",
                        "merged_into",
                        "last_activity_at",
                        "created_at");
        for (ExportRow e : rows) {
            OpportunityRow r = e.row();
            csv.row(
                    r.opportunityNo(),
                    r.status().name(),
                    r.queue().name(),
                    r.type().name(),
                    r.source().name(),
                    r.company(),
                    r.market(),
                    r.owner() == null ? null : r.owner().name(),
                    String.join(
                            "; ",
                            r.itemTitles().stream()
                                    .map(t -> t == null ? "" : t.en())
                                    .toList()),
                    e.contactName(),
                    e.email(),
                    e.phone(),
                    e.inquiryCount(),
                    r.nextFollowAt(),
                    e.closeReason(),
                    r.mergedInto(),
                    r.lastActivityAt(),
                    r.createdAt());
        }
        return csv.content();
    }

    // ------------------------------------------------------------ 联系方式与附件

    @Operation(operationId = "b2bRevealContact", summary = "查看联系方式明文（b2b:contact；理由必填，审计 b2b:contact:view）")
    @PostMapping("/opportunities/{no}/contact/reveal")
    @RequirePermission(Permissions.B2B_CONTACT)
    ResponseEntity<B2bContactReveal> reveal(
            @PathVariable String no, @Valid @RequestBody B2bRevealRequest req, HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        Long contactId = blank(req.contactId()) ? null : (Long) bodyId(req.contactId());
        OpportunityAdminApi.ContactReveal r = support.audited(
                http,
                "b2b:contact:view",
                "b2b_contact",
                OpportunityAdminApi.ContactReveal::contactId,
                Map.of("opportunityNo", no),
                B2bAdminSupport.reason(req.reason()),
                () -> opportunities.reveal(no, contactId, viewer));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(B2bContactReveal.of(r));
    }

    @Operation(operationId = "b2bDownloadAttachment", summary = "下载询盘附件（先写审计再取；一律 attachment，不预览；内容未做病毒扫描）")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/octet-stream",
                            schema = @Schema(type = "string", format = "binary")))
    @GetMapping("/opportunities/{no}/attachments/{attachmentId}")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    ResponseEntity<byte[]> attachment(
            @PathVariable String no, @PathVariable String attachmentId, HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        long id = id(attachmentId);
        support.audited(
                http,
                "b2b:attachment:download",
                "b2b_attachment",
                id,
                Map.of("opportunityNo", no),
                () -> opportunities.requireAttachment(no, id, viewer));
        // 审计已提交，取对象在事务外；期间商机被合并走的按未找到
        AttachmentContent a = attachments.read(id, viewer.staffId());
        if (!a.opportunityNo().equals(no)) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .cacheControl(CacheControl.noStore())
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(a.fileName() == null ? "attachment" : a.fileName(), StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(a.bytes());
    }

    // ------------------------------------------------------------ 动作

    @Operation(operationId = "b2bCreateOpportunity", summary = "手工建商机（来源 MANUAL，不发确认信；业务员建的归自己，主管可指定负责人；requestId 幂等）")
    @PostMapping("/opportunities")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bOpportunityCreated create(
            @Valid @RequestBody B2bOpportunityCreateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        return idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.opportunity.create",
                idempotencyKey,
                req,
                B2bOpportunityCreated.class,
                () -> {
                    // 提交自己开新事务并重试，不能套在审计的事务里；requestId 幂等，审计失败后重试会补记
                    InquiryReceipt r = opportunities.createManual(
                            new ManualInquiryCommand(
                                    req.requestId(),
                                    req.type(),
                                    req.company(),
                                    req.contactName(),
                                    req.email(),
                                    req.phone(),
                                    req.market(),
                                    req.quantityNote(),
                                    req.message(),
                                    req.productNote(),
                                    req.listingSlugs(),
                                    req.language(),
                                    blank(req.ownerId()) ? null : (Long) bodyId(req.ownerId())),
                            viewer);
                    support.audited(
                            http,
                            "b2b:opportunity:create",
                            TARGET,
                            r.opportunityNo(),
                            Map.of("inquiryNo", r.inquiryNo()),
                            () -> {});
                    return new B2bOpportunityCreated(r.opportunityNo(), r.inquiryNo());
                });
    }

    @Operation(operationId = "b2bOpportunityStatus", summary = "改状态（可跳级；LOST / INVALID 必填原因）")
    @PostMapping("/opportunities/{no}/status")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bOpportunityAck status(
            @PathVariable String no,
            @Valid @RequestBody B2bStatusRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        return act(
                http,
                viewer,
                no,
                "status",
                idempotencyKey,
                req,
                Map.of("version", req.version(), "status", req.status().name()),
                () -> opportunities.changeStatus(no, req.version(), req.status(), req.reason(), viewer));
    }

    @Operation(operationId = "b2bReopenOpportunity", summary = "重开已关闭的商机到跟进中（主管）")
    @PostMapping("/opportunities/{no}/reopen")
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    B2bOpportunityAck reopen(
            @PathVariable String no,
            @Valid @RequestBody B2bReopenRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        return act(
                http,
                viewer,
                no,
                "reopen",
                idempotencyKey,
                req,
                Map.of("version", req.version()),
                () -> opportunities.reopen(no, req.version(), req.reason(), viewer));
    }

    @Operation(operationId = "b2bClaimOpportunity", summary = "领取未分派的商机")
    @PostMapping("/opportunities/{no}/claim")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bOpportunityAck claim(
            @PathVariable String no,
            @Valid @RequestBody B2bVersionRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        return act(
                http,
                viewer,
                no,
                "claim",
                idempotencyKey,
                req,
                Map.of("version", req.version()),
                () -> opportunities.claim(no, req.version(), viewer));
    }

    @Operation(operationId = "b2bTransferOpportunity", summary = "转交给在职且有商机权限的员工（新负责人收邮件）")
    @PostMapping("/opportunities/{no}/transfer")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bOpportunityAck transfer(
            @PathVariable String no,
            @Valid @RequestBody B2bTransferRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        long staffId = bodyId(req.staffId());
        return act(
                http,
                viewer,
                no,
                "transfer",
                idempotencyKey,
                req,
                Map.of("version", req.version(), "staffId", req.staffId()),
                () -> opportunities.transfer(no, req.version(), staffId, req.note(), viewer));
    }

    @Operation(operationId = "b2bNoteOpportunity", summary = "记备注（只内部可见）")
    @PostMapping("/opportunities/{no}/notes")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bOpportunityAck note(
            @PathVariable String no,
            @Valid @RequestBody B2bNoteRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        return act(
                http,
                viewer,
                no,
                "note",
                idempotencyKey,
                req,
                Map.of(),
                () -> opportunities.addNote(no, req.text(), viewer));
    }

    @Operation(operationId = "b2bFollowUpOpportunity", summary = "设置或清除下次跟进时间")
    @PostMapping("/opportunities/{no}/follow-up")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bOpportunityAck followUp(
            @PathVariable String no,
            @Valid @RequestBody B2bFollowUpRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        return act(
                http,
                viewer,
                no,
                "follow-up",
                idempotencyKey,
                req,
                Map.of("version", req.version(), "nextFollowAt", String.valueOf(req.nextFollowAt())),
                () -> opportunities.scheduleFollowUp(no, req.version(), req.nextFollowAt(), viewer));
    }

    @Operation(operationId = "b2bMergeOpportunity", summary = "把 sourceNo 合并到这一条（主管）")
    @PostMapping("/opportunities/{no}/merge")
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    B2bOpportunityAck merge(
            @PathVariable String no,
            @Valid @RequestBody B2bMergeRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        return act(
                http,
                viewer,
                no,
                "merge",
                idempotencyKey,
                req,
                Map.of("version", req.version(), "sourceNo", req.sourceNo()),
                () -> opportunities.merge(no, req.version(), req.sourceNo(), viewer));
    }

    private B2bOpportunityAck act(
            HttpServletRequest http,
            B2bViewer viewer,
            String no,
            String action,
            String idempotencyKey,
            Object body,
            Map<String, Object> detail,
            Runnable work) {
        return idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.opportunity." + action,
                idempotencyKey,
                Map.of("no", no, "body", body),
                B2bOpportunityAck.class,
                () -> {
                    support.audited(http, auditAction(action), TARGET, no, detail, work);
                    return new B2bOpportunityAck(no);
                });
    }

    private static String auditAction(String action) {
        return switch (action) {
            case "status" -> "b2b:opportunity:status";
            case "reopen" -> "b2b:opportunity:reopen";
            case "claim" -> "b2b:opportunity:claim";
            case "transfer" -> "b2b:opportunity:transfer";
            case "note" -> "b2b:opportunity:note";
            case "follow-up" -> "b2b:opportunity:follow-up";
            case "merge" -> "b2b:opportunity:merge";
            default -> throw new BizException(CommonError.COMMON_INTERNAL);
        };
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
