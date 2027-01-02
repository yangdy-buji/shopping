package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.DelayNoticeView;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.BatchLabelCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.CreateHandoverCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.DeliveryOrderQuery;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.DeliveryOrderRowView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.HandoverView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ImportTrackingCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.LabelOutcome;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.OutboundResult;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackageInput;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackageLine;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PrintContent;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.RegisterShipByCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ScanOutboundCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipPackageInput;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipResult;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.UpdateTrackingCommand;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“发货中心”（#32）：打单队列（含失败原因）、批量打单、合并打印面单与拣货单、作废、扫码出库（兼容键盘楔式扫码枪）、交接单、
 * 手工发货（商家配送与平台配送待打单的发货单：录入运单号、CSV 导入、改运单号）、FTC 新发货日登记与延迟通知记录、改地址风控复核解除。
 * 权限点 fulfillment:ship（风控复核 fulfillment:risk_review）；写操作与审计同一事务。批量打单与合并打印含外部调用，不包在事务里，审计随后单独记。
 * 列表只展示城市与州，不含收件人姓名与街道。
 */
@Tag(name = "admin-shipping")
@RestController
@RequestMapping("/api/admin/v1/fulfillment")
class ShippingCenterAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final SellerFulfillmentApi seller;
    private final FulfillmentApi fulfillment;
    private final MerchantApi merchants;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ShippingCenterAdminController(
            SellerFulfillmentApi seller,
            FulfillmentApi fulfillment,
            MerchantApi merchants,
            AuditApi audit,
            TransactionTemplate tx) {
        this.seller = seller;
        this.fulfillment = fulfillment;
        this.merchants = merchants;
        this.audit = audit;
        this.tx = tx;
    }

    /** @param sellerName 商家名称；平台自营为空 */
    record ShipDeliveryRow(
            String deliveryNo,
            String orderNo,
            String sellerName,
            DeliveryBy deliveryBy,
            String deliveryType,
            String itemsSummary,
            String shipToCityState,
            String status,
            String labelFailReason,
            String serviceLevel,
            String trackingNo,
            boolean signatureRequired,
            boolean insured,
            boolean addressChanged,
            int addressVersion,
            Instant autoLabelAt,
            Instant promisedShipBy,
            Instant currentShipBy,
            String labelFailDetail) {
        static ShipDeliveryRow of(DeliveryOrderRowView v, String sellerName) {
            return new ShipDeliveryRow(
                    v.deliveryNo(),
                    v.orderNo(),
                    sellerName,
                    v.deliveryBy(),
                    v.deliveryType(),
                    v.itemsSummary(),
                    v.shipToCityState(),
                    v.status().name(),
                    v.labelFailReason() == null ? null : v.labelFailReason().name(),
                    v.serviceLevel(),
                    v.trackingNo(),
                    v.signatureRequired(),
                    v.insured(),
                    v.addressChanged(),
                    v.addressVersion(),
                    v.autoLabelAt(),
                    v.promisedShipBy(),
                    v.currentShipBy(),
                    v.labelFailDetail());
        }
    }

    record ShipDeliveryPage(List<ShipDeliveryRow> items, long total, int page, int size) {}

    @Operation(
            summary =
                    "发货单列表（tab：PENDING_LABEL / LABEL_FAILED / LABELED / TO_HANDOVER / SHIPPED / TO_SHIP / OVERDUE / SHIPPED_NO_PICKUP / SELLER_SHIPPED / RISK_HOLD / DISPUTE_HOLD / RESHIP / ALL）；RISK_HOLD 含所有商家，其余只有自营")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @GetMapping("/deliveries")
    ShipDeliveryPage deliveries(
            @RequestParam(defaultValue = "PENDING_LABEL") String tab,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) String carrierCode,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageQuery paging = new PageQuery(page, size);
        // 复核由平台统一做：商家的发货单也在这里放行，否则没有人能解除（变更 iteration-5 #1082）
        PageResult<DeliveryOrderRowView> r = "RISK_HOLD".equals(tab)
                ? seller.listRiskHolds(keyword, paging)
                : seller.listDeliveryOrders(new DeliveryOrderQuery(
                        SELLER, tab, optionalWarehouseId(warehouseId), carrierCode, keyword, paging));
        Map<Long, String> names = new HashMap<>();
        return new ShipDeliveryPage(
                r.items().stream()
                        .map(v -> ShipDeliveryRow.of(
                                v,
                                v.sellerId() == SELLER
                                        ? null
                                        : names.computeIfAbsent(
                                                v.sellerId(),
                                                id -> merchants.getSeller(id).name())))
                        .toList(),
                r.total(),
                r.page(),
                r.size());
    }

    record ShipPackageItem(String itemId, String quantity) {}

    record ShipPackageRow(
            String packageNo,
            String direction,
            String bizNo,
            String carrierCode,
            String serviceLevel,
            String trackingNo,
            String status,
            String trackStatus,
            String latestEvent,
            Instant outboundAt,
            Instant deliveredAt,
            boolean signatureRequired,
            List<ShipPackageItem> items) {
        static ShipPackageRow of(PackageView p) {
            return new ShipPackageRow(
                    p.packageNo(),
                    p.direction().name(),
                    p.bizNo(),
                    p.carrierCode(),
                    p.serviceLevel(),
                    p.trackingNo(),
                    p.status().name(),
                    p.trackStatus().name(),
                    p.latestEvent(),
                    p.outboundAt(),
                    p.deliveredAt(),
                    p.signatureRequired(),
                    p.items().stream()
                            .map(i -> new ShipPackageItem(
                                    String.valueOf(i.itemId()), i.quantity().toString()))
                            .toList());
        }
    }

    @Operation(summary = "子单的包裹（作废、重打用）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @GetMapping("/orders/{orderNo}/packages")
    List<ShipPackageRow> packages(@PathVariable String orderNo) {
        if (fulfillment.listDeliveries(orderNo).stream().noneMatch(d -> d.sellerId() == SELLER)) {
            return List.of();
        }
        return fulfillment.listPackages(orderNo).stream()
                .map(ShipPackageRow::of)
                .toList();
    }

    record ShipDelayNotice(
            String deliveryNo,
            int seq,
            LocalDate originalShipBy,
            LocalDate newShipBy,
            boolean consentRequired,
            Instant consentDeadlineAt,
            Instant sentAt,
            String response,
            Instant respondedAt,
            String consent,
            String outcome,
            String responseSource) {
        static ShipDelayNotice of(DelayNoticeView n) {
            return new ShipDelayNotice(
                    n.deliveryNo(),
                    n.seq(),
                    n.originalShipBy(),
                    n.newShipBy(),
                    n.consentRequired(),
                    n.consentDeadlineAt(),
                    n.sentAt(),
                    n.response() == null ? null : n.response().name(),
                    n.respondedAt(),
                    n.consent() == null ? null : n.consent().name(),
                    n.outcome().name(),
                    n.responseSource() == null ? null : n.responseSource().name());
        }
    }

    @Operation(summary = "FTC 延迟通知记录与买家回复（订单详情）")
    @RequirePermission({Permissions.FULFILLMENT_SHIP, Permissions.TRADE_ORDER_READ})
    @GetMapping("/orders/{orderNo}/delay-notices")
    List<ShipDelayNotice> delayNotices(@PathVariable String orderNo) {
        return seller.listDelayNotices(SELLER, orderNo).stream()
                .map(ShipDelayNotice::of)
                .toList();
    }

    /** 人工打单覆盖：按行拆包（itemId、数量字符串）、箱规、实际称重（oz，字符串）。 */
    record ShipLabelOverride(String deliveryNo, List<ShipPackageItem> items, String packagingCode, String weightOz) {}

    record ShipBatchLabelRequest(@NotEmpty List<String> deliveryNos, List<ShipLabelOverride> overrides) {}

    record ShipLabelOutcome(
            String deliveryNo, boolean success, String packageNo, String trackingNo, String failReason) {
        static ShipLabelOutcome of(LabelOutcome o) {
            return new ShipLabelOutcome(
                    o.deliveryNo(),
                    o.success(),
                    o.packageNo(),
                    o.trackingNo(),
                    o.failReason() == null ? null : o.failReason().name());
        }
    }

    @Operation(summary = "批量打单（逐单返回结果；失败的留在打单异常队列并显示原因）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/labels/batch")
    List<ShipLabelOutcome> batchLabels(@Valid @RequestBody ShipBatchLabelRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        List<PackageInput> overrides = req.overrides() == null
                ? List.of()
                : req.overrides().stream()
                        .map(o -> new PackageInput(
                                o.deliveryNo(),
                                0,
                                o.items() == null
                                        ? List.of()
                                        : o.items().stream()
                                                .map(ShippingCenterAdminController::line)
                                                .toList(),
                                o.packagingCode(),
                                o.weightOz() == null || o.weightOz().isBlank() ? null : decimal(o.weightOz())))
                        .toList();
        List<ShipLabelOutcome> out = seller
                .batchCreateLabels(new BatchLabelCommand(SELLER, req.deliveryNos(), overrides, operator))
                .outcomes()
                .stream()
                .map(ShipLabelOutcome::of)
                .toList();
        tx.executeWithoutResult(s -> record(
                http,
                operator,
                "fulfillment:label:batch",
                "DELIVERY",
                String.join(",", req.deliveryNos()),
                Map.of(
                        "succeeded",
                        out.stream().filter(ShipLabelOutcome::success).count())));
        return out;
    }

    /** content 不传时面单与拣货单都打（兼容旧页面）。 */
    record ShipMergeRequest(@NotEmpty List<String> packageNos, PrintContent content) {}

    record ShipMergeResult(String batchNo, String downloadUrl) {}

    @Operation(summary = "打印面单或拣货单（content：LABEL 只面单、PICK_LIST 只拣货单、ALL 两者，缺省 ALL；返回下载地址，24 小时有效；重打同样走这里）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/labels/merge")
    ShipMergeResult merge(@Valid @RequestBody ShipMergeRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        PrintContent content = req.content() == null ? PrintContent.ALL : req.content();
        String batchNo = seller.mergeLabelsPdf(SELLER, req.packageNos(), content);
        tx.executeWithoutResult(s -> record(
                http,
                operator,
                "fulfillment:label:print",
                "LABEL_BATCH",
                batchNo,
                Map.of("packages", req.packageNos().size(), "content", content.name())));
        return new ShipMergeResult(batchNo, "/api/admin/v1/fulfillment/label-batches/" + batchNo);
    }

    @Operation(summary = "下载合并面单 PDF")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @GetMapping(path = "/label-batches/{batchNo}", produces = MediaType.APPLICATION_PDF_VALUE)
    ResponseEntity<byte[]> labelBatch(@PathVariable String batchNo) {
        byte[] pdf = seller.downloadLabelBatch(SELLER, batchNo);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"labels-" + batchNo + ".pdf\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    @Operation(summary = "作废面单（出库前、未挂交接批次；发货单回到打单队列）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/packages/{packageNo}/void")
    void voidLabel(@PathVariable String packageNo, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(s -> {
            seller.voidLabel(SELLER, packageNo, operator);
            record(http, operator, "fulfillment:label:void", "PACKAGE", packageNo, Map.of());
        });
    }

    record ShipScanRequest(@NotBlank String trackingNo) {}

    record ShipScanResult(
            String packageNo, String deliveryNo, String orderNo, String deliveryStatus, boolean allShipped) {
        static ShipScanResult of(OutboundResult r) {
            return new ShipScanResult(
                    r.packageNo(),
                    r.deliveryNo(),
                    r.orderNo(),
                    r.deliveryStatus().name(),
                    r.allShipped());
        }
    }

    @Operation(summary = "扫码出库（运单号；重复扫描返回同一结果）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/outbound/scan")
    ShipScanResult scan(@Valid @RequestBody ShipScanRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        return tx.execute(s -> {
            OutboundResult r = seller.confirmOutbound(
                    new ScanOutboundCommand(SELLER, req.trackingNo().trim(), operator));
            record(
                    http,
                    operator,
                    "fulfillment:outbound:scan",
                    "PACKAGE",
                    r.packageNo(),
                    Map.of("delivery", r.deliveryNo()));
            return ShipScanResult.of(r);
        });
    }

    /** @param alreadyReceived 此前已登记过退回入库（重复扫描，未重复触发售后） */
    record ShipReturnReceiveResult(String packageNo, String deliveryNo, String orderNo, boolean alreadyReceived) {}

    @Operation(
            operationId = "fulfillmentReceiveReturnToSender",
            summary = "退回签收：扫描承运商退回发件人的包裹（运单号），登记已退回入库并触发售后系统单（拒收 / 无人领取退款，地址原因买家可选重发）；"
                    + "重复扫描返回 alreadyReceived；非退回件 FUL_STATE_INVALID。与扫码出库分开（变更 iteration-5 #747）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/return-to-sender/receive")
    ShipReturnReceiveResult receiveReturnToSender(@Valid @RequestBody ShipScanRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        return tx.execute(s -> {
            SellerFulfillmentApi.ReturnReceiveResult r = seller.receiveReturnToSender(
                    new ScanOutboundCommand(SELLER, req.trackingNo().trim(), operator));
            record(
                    http,
                    operator,
                    "fulfillment:return-to-sender:receive",
                    "PACKAGE",
                    r.packageNo(),
                    Map.of("delivery", r.deliveryNo(), "repeat", r.alreadyReceived()));
            return new ShipReturnReceiveResult(r.packageNo(), r.deliveryNo(), r.orderNo(), r.alreadyReceived());
        });
    }

    record ShipHandoverRequest(
            @NotBlank String warehouseId, @NotBlank String carrierCode, LocalDate date) {}

    record ShipHandover(
            String batchNo,
            String warehouseId,
            String carrierCode,
            LocalDate date,
            int packageCount,
            String documentUrl) {
        static ShipHandover of(HandoverView v) {
            return new ShipHandover(
                    v.batchNo(),
                    String.valueOf(v.warehouseId()),
                    v.carrierCode(),
                    v.date(),
                    v.packageCount(),
                    v.documentUrl());
        }
    }

    @Operation(summary = "生成当日交接单（同一仓、承运商、业务日幂等，新出库的包裹并入同一批次）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/handovers")
    ShipHandover createHandover(@Valid @RequestBody ShipHandoverRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        HandoverView v = seller.createHandover(new CreateHandoverCommand(
                SELLER, warehouseId(req.warehouseId()), req.carrierCode(), req.date(), operator));
        tx.executeWithoutResult(s -> record(
                http,
                operator,
                "fulfillment:handover:create",
                "HANDOVER",
                v.batchNo(),
                Map.of("packages", v.packageCount())));
        return ShipHandover.of(v);
    }

    @Operation(summary = "交接单列表")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @GetMapping("/handovers")
    List<ShipHandover> handovers(
            @RequestParam(required = false) String warehouseId, @RequestParam(required = false) LocalDate date) {
        return seller.listHandovers(SELLER, optionalWarehouseId(warehouseId), date).stream()
                .map(ShipHandover::of)
                .toList();
    }

    record ShipByRequest(LocalDate newShipBy, String reason) {}

    @Operation(summary = "登记新的预计发货日（FTC 延迟通知使用；为空表示无法给出日期）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/deliveries/{deliveryNo}/ship-by")
    void registerShipBy(@PathVariable String deliveryNo, @RequestBody ShipByRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(s -> {
            seller.registerNewShipBy(
                    new RegisterShipByCommand(SELLER, deliveryNo, req.newShipBy(), req.reason(), operator));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("newShipBy", String.valueOf(req.newShipBy()));
            record(http, operator, "fulfillment:ship-by:register", "DELIVERY", deliveryNo, detail);
        });
    }

    @Operation(summary = "复核通过（改地址、测试单），解除暂停；含商家的发货单")
    @RequirePermission(Permissions.FULFILLMENT_RISK_REVIEW)
    @PostMapping("/deliveries/{deliveryNo}/risk-release")
    void releaseRisk(@PathVariable String deliveryNo, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(s -> {
            seller.releaseRiskHold(deliveryNo, operator);
            record(http, operator, "fulfillment:risk:release", "DELIVERY", deliveryNo, Map.of());
        });
    }

    // ---------------- 手工录运单号发货（商家配送；平台配送的 3PL 人工交接，iteration-5 #1053） ----------------

    record ShipCarrier(String carrierCode, String name, String trackingRegex, boolean requireNameAndUrl) {}

    @Operation(summary = "发货弹窗的承运商字典")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @GetMapping("/carriers")
    List<ShipCarrier> carriers() {
        return seller.listSellerCarriers().stream()
                .map(c -> new ShipCarrier(c.carrierCode(), c.name(), c.trackingRegex(), c.requireNameAndUrl()))
                .toList();
    }

    record ShipManualPackage(
            @NotBlank String carrierCode,
            String carrierNameOther,
            String trackingUrl,
            @NotBlank String trackingNo,
            List<ShipPackageItem> items) {}

    record ShipManualRequest(
            int addressVersion, @NotEmpty List<@Valid ShipManualPackage> packages, LocalDate newShipBy) {}

    record ShipManualResult(String deliveryNo, String status, List<String> packageNos, boolean allShipped) {
        static ShipManualResult of(ShipResult r) {
            return new ShipManualResult(r.deliveryNo(), r.status().name(), r.packageNos(), r.allShipped());
        }
    }

    @Operation(summary = "录入运单号发货（商家配送；平台配送未打面单的发货单；可拆多包裹按行分配；地址版本已变返回 FUL_ADDRESS_CHANGED）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/deliveries/{deliveryNo}/ship")
    ShipManualResult shipBySeller(
            @PathVariable String deliveryNo, @Valid @RequestBody ShipManualRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        return tx.execute(s -> {
            ShipResult r = seller.shipBySeller(new ShipCommand(
                    SELLER,
                    deliveryNo,
                    req.addressVersion(),
                    req.packages().stream()
                            .map(p -> new ShipPackageInput(
                                    p.carrierCode(),
                                    p.carrierNameOther(),
                                    p.trackingUrl(),
                                    p.trackingNo(),
                                    p.items() == null
                                            ? List.of()
                                            : p.items().stream()
                                                    .map(ShippingCenterAdminController::line)
                                                    .toList()))
                            .toList(),
                    req.newShipBy(),
                    operator));
            record(
                    http,
                    operator,
                    "fulfillment:seller:ship",
                    "DELIVERY",
                    deliveryNo,
                    Map.of("packages", r.packageNos().size()));
            return ShipManualResult.of(r);
        });
    }

    record ShipImportRequest(@NotBlank String csv) {}

    record ShipImportError(int rowNo, String deliveryNo, String code) {}

    record ShipImportResult(int succeeded, int failed, List<ShipImportError> errors) {}

    @Operation(summary = "CSV 批量导入运单号（范围同录入运单号发货；列 deliveryNo,carrierCode,trackingNo,itemId,quantity；逐行返回错误）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PostMapping("/tracking-imports")
    ShipImportResult importTracking(@Valid @RequestBody ShipImportRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        if (req.csv().length() > 500_000) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.fileIsTooLarge"));
        }
        var r = seller.importTracking(new ImportTrackingCommand(SELLER, req.csv(), operator));
        tx.executeWithoutResult(s -> record(
                http,
                operator,
                "fulfillment:seller:import",
                "DELIVERY",
                "csv",
                Map.of("succeeded", r.succeeded(), "failed", r.failed())));
        return new ShipImportResult(
                r.succeeded(),
                r.failed(),
                r.errors().stream()
                        .map(e -> new ShipImportError(e.rowNo(), e.deliveryNo(), e.code()))
                        .toList());
    }

    record ShipTrackingUpdate(
            @NotBlank String carrierCode, @NotBlank String trackingNo) {}

    @Operation(summary = "修改手工录入的运单号（揽收前、发货后 24 小时内限一次）")
    @RequirePermission(Permissions.FULFILLMENT_SHIP)
    @PutMapping("/packages/{packageNo}/tracking")
    void updateTracking(
            @PathVariable String packageNo, @Valid @RequestBody ShipTrackingUpdate req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(s -> {
            seller.updateTrackingNo(
                    new UpdateTrackingCommand(SELLER, packageNo, req.carrierCode(), req.trackingNo(), operator));
            record(http, operator, "fulfillment:seller:tracking-update", "PACKAGE", packageNo, Map.of());
        });
    }

    /** 可选仓库 id：空为不过滤；非数字返回 400（曾直接 Long.parseLong，非法输入落到 500）。 */
    static Long optionalWarehouseId(String s) {
        return s == null || s.isBlank() ? null : warehouseId(s);
    }

    static long warehouseId(String s) {
        try {
            long v = Long.parseLong(s.trim());
            if (v <= 0) {
                throw new NumberFormatException();
            }
            return v;
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidWarehouseId"));
        }
    }

    static PackageLine line(ShipPackageItem i) {
        try {
            return new PackageLine(Long.parseLong(i.itemId()), Quantity.of(i.quantity()));
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidItemOrQuantity"));
        }
    }

    static BigDecimal decimal(String s) {
        try {
            BigDecimal v = new BigDecimal(s.trim());
            if (v.signum() <= 0) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidWeight"));
        }
    }

    private void record(
            HttpServletRequest http,
            long operator,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", operator, SELLER, action, targetType, targetId, detail, null, http.getRemoteAddr()));
    }
}
