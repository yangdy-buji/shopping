package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ImportCredentialsCommand;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“凭证池”（专题“虚拟商品与租赁”“数字凭证”；迭代 5 切片 5A，变更 iteration-5 #10、#25）：按商品看可用 / 已分配 / 已作废数、
 * 导入（每行一条，明文只在本次请求内存中，入库加密；同一批次号幂等）、作废未分配的凭证、发放异常队列（凭证不足等）与人工重试。
 * 权限 fulfillment:credential（敏感）；导入、作废、重试记审计（不含凭证内容）。凭证内容在后台不可见。
 */
@Tag(name = "admin-credential-pool")
@RestController
@RequestMapping("/api/admin/v1/fulfillment/credentials")
class CredentialPoolAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final SellerFulfillmentApi seller;
    private final OfferInternalApi offers;
    private final AuditApi audit;

    CredentialPoolAdminController(SellerFulfillmentApi seller, OfferInternalApi offers, AuditApi audit) {
        this.seller = seller;
        this.offers = offers;
        this.audit = audit;
    }

    record CredentialPoolRow(
            String offerId, String title, String sellerSku, int available, int allocated, int voided, boolean low) {}

    /** @param codes 每行一条凭证（可直接粘贴 CSV 的第一列；空行忽略） */
    record CredentialImportRequest(String offerId, String batchNo, String codes) {
        @Override
        public String toString() {
            return "CredentialImportRequest[offerId=" + offerId + ", batchNo=" + batchNo + "]";
        }
    }

    record CredentialImportResponse(String batchNo, int imported, int duplicates, int rejected, int availableAfter) {}

    record CredentialPoolItem(
            String id, String batchNo, String fingerprint, String status, Instant allocatedAt, Instant createdAt) {}

    record VirtualFailureRow(
            String fulfillmentNo,
            String orderNo,
            String type,
            String lastError,
            int retryCount,
            Instant nextRetryAt,
            Instant createdAt) {}

    @Operation(summary = "凭证池概况（按商品）")
    @RequirePermission(Permissions.FULFILLMENT_CREDENTIAL)
    @GetMapping
    List<CredentialPoolRow> pools() {
        List<SellerFulfillmentApi.CredentialPoolView> pools = seller.listCredentialPools(SELLER);
        Map<Long, OfferSnapshotView> snaps = snapshots(pools.stream()
                .map(SellerFulfillmentApi.CredentialPoolView::offerId)
                .toList());
        return pools.stream()
                .map(p -> {
                    OfferSnapshotView o = snaps.get(p.offerId());
                    return new CredentialPoolRow(
                            String.valueOf(p.offerId()),
                            o == null ? null : o.title(),
                            o == null ? null : o.sellerSku(),
                            p.available(),
                            p.allocated(),
                            p.voided(),
                            p.low());
                })
                .toList();
    }

    @Operation(summary = "导入凭证（每行一条；batchNo 幂等；offer 须为本商家的数字凭证商品）")
    @RequirePermission(Permissions.FULFILLMENT_CREDENTIAL)
    @PostMapping("/imports")
    CredentialImportResponse importCodes(@RequestBody CredentialImportRequest req, HttpServletRequest http) {
        long offerId = VoucherDeskAdminController.id(req.offerId(), "offerId");
        OfferSnapshotView o = snapshots(List.of(offerId)).get(offerId);
        if (o == null || o.sellerId() != SELLER || o.fulfillmentType() != FulfillmentType.CREDENTIAL) {
            throw new BizException(
                    FulfillmentError.FUL_CREDENTIAL_IMPORT_INVALID,
                    MessageText.variant(FulfillmentError.FUL_CREDENTIAL_IMPORT_INVALID, "offer"));
        }
        long operator = Auth.admin(http).accountId();
        List<String> codes = lines(req.codes());
        var r = seller.importCredentials(new ImportCredentialsCommand(SELLER, offerId, req.batchNo(), codes, operator));
        record(
                http,
                operator,
                "fulfillment:credential:import",
                String.valueOf(offerId),
                Map.of(
                        "batchNo",
                        r.batchNo(),
                        "imported",
                        r.imported(),
                        "duplicates",
                        r.duplicates(),
                        "rejected",
                        r.rejected()));
        return new CredentialImportResponse(
                r.batchNo(), r.imported(), r.duplicates(), r.rejected(), r.availableAfter());
    }

    @Operation(summary = "凭证明细（不含内容，只显示指纹前 8 位）")
    @RequirePermission(Permissions.FULFILLMENT_CREDENTIAL)
    @GetMapping("/{offerId}/items")
    PageResult<CredentialPoolItem> items(
            @PathVariable String offerId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return seller.listCredentialPoolItems(
                        SELLER, VoucherDeskAdminController.id(offerId, "offerId"), status, new PageQuery(page, size))
                .map(i -> new CredentialPoolItem(
                        String.valueOf(i.id()),
                        i.batchNo(),
                        i.fingerprintPrefix(),
                        i.status(),
                        i.allocatedAt(),
                        i.createdAt()));
    }

    @Operation(summary = "作废未分配的凭证")
    @RequirePermission(Permissions.FULFILLMENT_CREDENTIAL)
    @PostMapping("/items/{poolId}/void")
    void voidItem(@PathVariable String poolId, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        long id = VoucherDeskAdminController.id(poolId, "poolId");
        seller.voidCredential(SELLER, id, operator);
        record(http, operator, "fulfillment:credential:void", String.valueOf(id), Map.of());
    }

    @Operation(summary = "发券 / 发凭证异常队列（凭证不足等待人工处理）")
    @RequirePermission(Permissions.FULFILLMENT_CREDENTIAL)
    @GetMapping("/failures")
    List<VirtualFailureRow> failures() {
        return seller.listVirtualFailures(SELLER).stream()
                .map(f -> new VirtualFailureRow(
                        f.fulfillmentNo(),
                        f.orderNo(),
                        f.type().name(),
                        f.lastError(),
                        f.retryCount(),
                        f.nextRetryAt(),
                        f.createdAt()))
                .toList();
    }

    @Operation(summary = "人工重试发放（补充凭证后）")
    @RequirePermission(Permissions.FULFILLMENT_CREDENTIAL)
    @PostMapping("/failures/{orderNo}/retry")
    void retry(@PathVariable String orderNo, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        seller.retryVirtualFulfillment(SELLER, orderNo, operator);
        record(http, operator, "fulfillment:virtual:retry", orderNo, Map.of());
    }

    /** 每行一条：去掉首尾空白与 CSV 首列外的列（含逗号时取第一列，不支持带引号的值）。 */
    static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        for (String line : text.split("\\r?\\n")) {
            String v = line.strip();
            if (v.isEmpty()) {
                continue;
            }
            out.add(v);
        }
        return out;
    }

    private Map<Long, OfferSnapshotView> snapshots(List<Long> ids) {
        Map<Long, OfferSnapshotView> out = new HashMap<>();
        for (int i = 0; i < ids.size(); i += 200) {
            for (OfferSnapshotView v : offers.batchGetOfferSnapshot(ids.subList(i, Math.min(ids.size(), i + 200)))) {
                out.put(v.offerId(), v);
            }
        }
        return out;
    }

    private void record(
            HttpServletRequest http, long operator, String action, String target, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                SELLER,
                action,
                "CREDENTIAL_POOL",
                target,
                detail,
                null,
                http.getRemoteAddr()));
    }
}
