package com.yuanyuan.web.admin.inventory;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.BuyerAssetApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 库存调整（管理后台“库存管理”）：库存列表、调整单（入库 / 调整 / 盘点 / 报损 / 残次处置）提交与确认、安全库存、流水、仓库列表。
 * 员工的商家视角固定 seller_id = 1；id 与数量以字符串返回（API 规范 §2）。写操作与审计在同一事务内。
 * 商品名称与 sellerSku 由本接口从商品模块（OfferInternalApi / OfferSellerApi）补充，库存模块不调用商品；
 * 到货通知订阅人数来自用户模块的到货提醒（切片 U1）。
 */
@Tag(name = "admin-inventory")
@RestController
@RequestMapping("/api/admin/v1/inventory")
class InventoryAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final StockManageApi stock;
    private final WarehouseAdminApi warehouses;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final OfferInternalApi offers;
    private final OfferSellerApi sellerOffers;

    private final BuyerAssetApi buyerAssets;

    InventoryAdminController(
            StockManageApi stock,
            WarehouseAdminApi warehouses,
            AuditApi audit,
            TransactionTemplate tx,
            OfferInternalApi offers,
            OfferSellerApi sellerOffers,
            BuyerAssetApi buyerAssets) {
        this.buyerAssets = buyerAssets;
        this.stock = stock;
        this.warehouses = warehouses;
        this.audit = audit;
        this.tx = tx;
        this.offers = offers;
        this.sellerOffers = sellerOffers;
    }

    record StockItem(
            String offerId,
            String productId,
            String sellerSku,
            String title,
            String warehouseId,
            String warehouseCode,
            String available,
            String locked,
            String committed,
            String defective,
            String safetyStock,
            String lowStockThreshold,
            boolean lowStock,
            boolean inStock,
            Long stockAlertSubscribers,
            Instant updatedAt) {}

    record WarehouseItem(
            String warehouseId,
            String code,
            String name,
            String type,
            String operatorType,
            String state,
            String city,
            String postalCode,
            String timezone,
            LocalTime cutoffTime,
            int handlingDays,
            boolean isDefault,
            String status,
            int priority,
            List<String> capabilities,
            int version) {}

    record AdjustmentLineRequest(
            @NotBlank String offerId, @NotBlank String quantity, String unitCost) {}

    /** requestId 为空时取请求头 Idempotency-Key。 */
    record SubmitAdjustmentRequest(
            String requestId,
            @NotBlank String warehouseId,
            @NotBlank String type,
            @NotEmpty List<@Valid AdjustmentLineRequest> lines,
            String remark,
            String supplierName,
            String poRef,
            String recoveryAmount) {}

    record SubmitAdjustmentResponse(String adjustmentNo) {}

    record AdjustmentItem(
            String offerId, String quantity, String unitCost, String beforeAvailable, String afterAvailable) {}

    record AdjustmentRecord(
            String adjustmentNo,
            String warehouseId,
            String type,
            String status,
            String remark,
            String supplierName,
            String poRef,
            String recoveryAmount,
            String operatorId,
            Instant createdAt,
            Instant confirmedAt,
            List<AdjustmentItem> items) {}

    /** 期初库存（切片 D2，变更 iteration-4 #405）：每仓一次，提交即确认；unitCost 必填。 */
    record OpeningBalanceRequest(
            @NotBlank String warehouseId, @NotEmpty List<@Valid AdjustmentLineRequest> lines, String remark) {}

    record SafetyStockRequest(
            @NotBlank String warehouseId, @NotBlank String safetyStock, String lowStockThreshold) {}

    record StockLogItem(
            String id,
            String offerId,
            String warehouseId,
            String bizType,
            String bizNo,
            String itemId,
            String deltaAvailable,
            String deltaLocked,
            String deltaCommitted,
            String deltaDefective,
            String afterAvailable,
            String afterLocked,
            String afterCommitted,
            String afterDefective,
            String reason,
            String operator,
            Instant createdAt) {}

    // 发货员生成交接单要选仓（原来写死仓 id 1，验证站上交接单永远“没有可交接的包裹”，后台验收 2026-12-18）
    @Operation(summary = "仓库列表")
    @RequirePermission({Permissions.INVENTORY_ADJUST, Permissions.INVENTORY_WAREHOUSE, Permissions.FULFILLMENT_SHIP})
    @GetMapping("/warehouses")
    List<WarehouseItem> warehouses() {
        return warehouses.listWarehouses(SELLER).stream()
                .map(w -> new WarehouseItem(
                        String.valueOf(w.id()),
                        w.code(),
                        w.name(),
                        w.type(),
                        w.operatorType(),
                        w.address().state(),
                        w.address().city(),
                        w.address().postalCode(),
                        w.timezone(),
                        w.cutoffTime(),
                        w.handlingDays(),
                        w.isDefault(),
                        w.status(),
                        w.priority(),
                        List.copyOf(w.capabilities()),
                        w.version()))
                .toList();
    }

    @Operation(summary = "库存列表（keyword：数字匹配 offerId / productId，否则按商品标题或 sellerSku 匹配）")
    @RequirePermission(Permissions.INVENTORY_ADJUST)
    @GetMapping("/stocks")
    PageResult<StockItem> stocks(
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean lowStockOnly,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        String k = keyword == null ? "" : keyword.trim();
        List<Long> offerIds = null;
        String idKeyword = null;
        if (!k.isEmpty()) {
            if (k.chars().allMatch(Character::isDigit)) {
                idKeyword = k;
            } else {
                // 标题 / sellerSku 由商品模块解析成 offerId，再交给库存按 id 过滤（库存不读商品表）
                offerIds = keywordOfferIds(k);
            }
        }
        PageResult<StockManageApi.StockRowView> r = stock.listStock(new StockManageApi.StockListQuery(
                SELLER, optionalId(warehouseId), idKeyword, lowStockOnly, offerIds, new PageQuery(page, size)));
        Map<Long, OfferInternalApi.OfferSnapshotView> snapshots = snapshots(r.items().stream()
                .map(StockManageApi.StockRowView::offerId)
                .distinct()
                .toList());
        Map<Long, Long> subscribers = buyerAssets.countWaitingAlerts(r.items().stream()
                .map(StockManageApi.StockRowView::offerId)
                .distinct()
                .toList());
        return r.map(v -> {
            OfferInternalApi.OfferSnapshotView o = snapshots.get(v.offerId());
            return new StockItem(
                    String.valueOf(v.offerId()),
                    String.valueOf(v.productId()),
                    o == null ? null : o.sellerSku(),
                    o == null ? null : o.title(),
                    String.valueOf(v.warehouseId()),
                    v.warehouseCode(),
                    qty(v.available()),
                    qty(v.locked()),
                    qty(v.committed()),
                    qty(v.defective()),
                    qty(v.safetyStock()),
                    qty(v.lowStockThreshold()),
                    v.lowStock(),
                    v.inStock(),
                    subscribers.getOrDefault(v.offerId(), 0L),
                    v.updatedAt());
        });
    }

    private static final int MAX_KEYWORD_OFFERS = 200;

    /** 关键词命中的 offer id，最多 MAX_KEYWORD_OFFERS 个；按 PageQuery 上限（100）翻页读取。 */
    private List<Long> keywordOfferIds(String keyword) {
        List<Long> ids = new ArrayList<>();
        for (int page = 1; ids.size() < MAX_KEYWORD_OFFERS; page++) {
            PageResult<CatalogAdminApi.OfferListItemView> r = sellerOffers.listOffers(
                    SELLER,
                    new CatalogAdminApi.OfferQuery(null, null, null, null, keyword, null),
                    new PageQuery(page, PageQuery.MAX_SIZE));
            r.items().stream()
                    .map(CatalogAdminApi.OfferListItemView::offerId)
                    .limit(MAX_KEYWORD_OFFERS - ids.size())
                    .forEach(ids::add);
            if (r.items().isEmpty() || (long) page * PageQuery.MAX_SIZE >= r.total()) {
                break;
            }
        }
        return ids;
    }

    private static final int SNAPSHOT_BATCH = 200;

    private Map<Long, OfferInternalApi.OfferSnapshotView> snapshots(List<Long> offerIds) {
        Map<Long, OfferInternalApi.OfferSnapshotView> out = new HashMap<>();
        for (int i = 0; i < offerIds.size(); i += SNAPSHOT_BATCH) {
            for (OfferInternalApi.OfferSnapshotView o :
                    offers.batchGetOfferSnapshot(offerIds.subList(i, Math.min(offerIds.size(), i + SNAPSHOT_BATCH)))) {
                out.put(o.offerId(), o);
            }
        }
        return out;
    }

    @Operation(summary = "提交调整单（DRAFT）；幂等键 requestId 或请求头 Idempotency-Key")
    @RequirePermission(Permissions.INVENTORY_ADJUST)
    @PostMapping("/adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    SubmitAdjustmentResponse submit(
            @Valid @RequestBody SubmitAdjustmentRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        String requestId = req.requestId() != null && !req.requestId().isBlank() ? req.requestId() : idempotencyKey;
        if (requestId == null || requestId.isBlank()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.requestIdOrIdempotencyKeyIs"));
        }
        long operator = Auth.admin(http).accountId();
        List<StockManageApi.AdjustmentLine> lines = req.lines().stream()
                .map(l -> new StockManageApi.AdjustmentLine(
                        id(l.offerId()), decimal(l.quantity()), optionalDecimal(l.unitCost())))
                .toList();
        String no = inTx(() -> {
            String adjustmentNo = stock.submitAdjustment(new StockManageApi.AdjustmentCommand(
                    requestId,
                    SELLER,
                    id(req.warehouseId()),
                    req.type(),
                    lines,
                    req.remark(),
                    req.supplierName(),
                    req.poRef(),
                    optionalDecimal(req.recoveryAmount()),
                    operator));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("type", req.type());
            detail.put("warehouseId", req.warehouseId());
            detail.put("lines", req.lines().size());
            record(http, operator, "inventory:adjustment:submit", "STOCK_ADJUSTMENT", adjustmentNo, detail, requestId);
            return adjustmentNo;
        });
        return new SubmitAdjustmentResponse(no);
    }

    @Operation(summary = "调整单列表（含明细）")
    @RequirePermission(Permissions.INVENTORY_ADJUST)
    @GetMapping("/adjustments")
    PageResult<AdjustmentRecord> adjustments(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return stock.listAdjustments(new StockManageApi.AdjustmentQuery(SELLER, status, new PageQuery(page, size)))
                .map(InventoryAdminController::adjustmentRecord);
    }

    @Operation(summary = "确认调整单（写库存与流水）")
    @RequirePermission(Permissions.INVENTORY_ADJUST)
    @PostMapping("/adjustments/{adjustmentNo}/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirm(@PathVariable String adjustmentNo, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        inTx(() -> {
            stock.confirmAdjustment(SELLER, adjustmentNo, operator);
            record(http, operator, "inventory:adjustment:confirm", "STOCK_ADJUSTMENT", adjustmentNo, Map.of(), null);
            return null;
        });
    }

    @Operation(summary = "取消调整单（仅 DRAFT）")
    @RequirePermission(Permissions.INVENTORY_ADJUST)
    @PostMapping("/adjustments/{adjustmentNo}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@PathVariable String adjustmentNo, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        inTx(() -> {
            stock.cancelAdjustment(SELLER, adjustmentNo, operator);
            record(http, operator, "inventory:adjustment:cancel", "STOCK_ADJUSTMENT", adjustmentNo, Map.of(), null);
            return null;
        });
    }

    @Operation(summary = "录入期初库存（每仓一次，提交即确认；数量加到可售、按单价定移动加权成本，结算记 借 INVENTORY_ASSET 贷 OPENING_BALANCE_EQUITY）")
    @RequirePermission(Permissions.INVENTORY_OPENING_BALANCE)
    @PostMapping("/opening-balance")
    @ResponseStatus(HttpStatus.CREATED)
    SubmitAdjustmentResponse recordOpeningBalance(
            @Valid @RequestBody OpeningBalanceRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        long warehouseId = id(req.warehouseId());
        List<StockManageApi.AdjustmentLine> lines = req.lines().stream()
                .map(l -> new StockManageApi.AdjustmentLine(
                        id(l.offerId()), decimal(l.quantity()), optionalDecimal(l.unitCost())))
                .toList();
        String no = inTx(() -> {
            String adjustmentNo = stock.recordOpeningBalance(
                    new StockManageApi.OpeningBalanceCommand(SELLER, warehouseId, lines, req.remark(), operator));
            BigDecimal value = lines.stream()
                    .map(l -> l.unitCost() == null
                            ? BigDecimal.ZERO
                            : l.unitCost().multiply(l.quantity()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("warehouseId", req.warehouseId());
            detail.put("lines", lines.size());
            detail.put(
                    "value", value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
            record(http, operator, "inventory:opening-balance", "STOCK_ADJUSTMENT", adjustmentNo, detail, null);
            return adjustmentNo;
        });
        return new SubmitAdjustmentResponse(no);
    }

    @Operation(summary = "已录入的期初库存（每仓至多一张 OPENING 调整单）")
    @RequirePermission(Permissions.INVENTORY_OPENING_BALANCE)
    @GetMapping("/opening-balance")
    List<AdjustmentRecord> openingBalances() {
        return stock.listOpeningBalances(SELLER).stream()
                .map(InventoryAdminController::adjustmentRecord)
                .toList();
    }

    @Operation(summary = "设置安全库存与低库存阈值（阈值为空用默认值）")
    @RequirePermission(Permissions.INVENTORY_ADJUST)
    @PutMapping("/stocks/{offerId}/safety-stock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void safetyStock(
            @PathVariable String offerId, @Valid @RequestBody SafetyStockRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        BigDecimal safety = decimal(req.safetyStock());
        BigDecimal threshold = optionalDecimal(req.lowStockThreshold());
        inTx(() -> {
            stock.setSafetyStock(new StockManageApi.SetSafetyStockCommand(
                    SELLER, id(offerId), id(req.warehouseId()), safety, threshold, operator));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("warehouseId", req.warehouseId());
            detail.put("safetyStock", req.safetyStock());
            detail.put("lowStockThreshold", req.lowStockThreshold());
            record(http, operator, "inventory:safety-stock", "STOCK", offerId, detail, null);
            return null;
        });
    }

    @Operation(summary = "库存流水")
    @RequirePermission(Permissions.INVENTORY_ADJUST)
    @GetMapping("/logs")
    PageResult<StockLogItem> logs(
            @RequestParam(required = false) String offerId,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) String bizNo,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return stock.listLogs(new StockManageApi.StockLogQuery(
                        SELLER,
                        optionalId(offerId),
                        optionalId(warehouseId),
                        bizNo,
                        from,
                        to,
                        new PageQuery(page, size)))
                .map(l -> new StockLogItem(
                        String.valueOf(l.id()),
                        String.valueOf(l.offerId()),
                        String.valueOf(l.warehouseId()),
                        l.bizType(),
                        l.bizNo(),
                        String.valueOf(l.itemId()),
                        qty(l.deltaAvailable()),
                        qty(l.deltaLocked()),
                        qty(l.deltaCommitted()),
                        qty(l.deltaDefective()),
                        qty(l.afterAvailable()),
                        qty(l.afterLocked()),
                        qty(l.afterCommitted()),
                        qty(l.afterDefective()),
                        l.reason(),
                        l.operator(),
                        l.createdAt()));
    }

    static AdjustmentRecord adjustmentRecord(StockManageApi.AdjustmentView a) {
        return new AdjustmentRecord(
                a.adjustmentNo(),
                String.valueOf(a.warehouseId()),
                a.type(),
                a.status(),
                a.remark(),
                a.supplierName(),
                a.poRef(),
                a.recoveryAmount() == null ? null : a.recoveryAmount().toPlainString(),
                String.valueOf(a.operatorId()),
                a.createdAt(),
                a.confirmedAt(),
                a.items().stream()
                        .map(i -> new AdjustmentItem(
                                String.valueOf(i.offerId()),
                                qty(i.quantity()),
                                i.unitCost() == null ? null : i.unitCost().toPlainString(),
                                qty(i.beforeAvailable()),
                                qty(i.afterAvailable())))
                        .toList());
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    private void record(
            HttpServletRequest http,
            long operator,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail,
            String requestId) {
        audit.record(new AuditApi.AuditRecordCommand(
                requestId == null ? null : action + ":" + requestId,
                "ADMIN",
                operator,
                SELLER,
                action,
                targetType,
                targetId,
                detail,
                null,
                http.getRemoteAddr()));
    }

    static String qty(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private static final Set<Character> DIGITS = Set.of('0', '1', '2', '3', '4', '5', '6', '7', '8', '9');

    static long id(String s) {
        if (s == null || s.isEmpty() || s.length() > 19 || !s.chars().allMatch(c -> DIGITS.contains((char) c))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidId"));
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidId"));
        }
    }

    static Long optionalId(String s) {
        return s == null || s.isBlank() ? null : id(s);
    }

    static BigDecimal decimal(String s) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidNumber"));
        }
    }

    static BigDecimal optionalDecimal(String s) {
        return s == null || s.isBlank() ? null : decimal(s);
    }
}
