package com.yuanyuan.web.admin.product;

import static com.yuanyuan.web.admin.product.ProductAdminSupport.ids;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.strs;

import com.yuanyuan.aftersale.api.AftersaleRecallApi;
import com.yuanyuan.aftersale.api.AftersaleRecallApi.RecallStatsView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.product.api.ProductRecallApi;
import com.yuanyuan.product.api.ProductRecallApi.OpenRecallCommand;
import com.yuanyuan.product.api.ProductRecallApi.RecallStatus;
import com.yuanyuan.product.api.ProductRecallApi.RecallView;
import com.yuanyuan.product.api.RecallRemedy;
import com.yuanyuan.trade.api.TradeRecallApi;
import com.yuanyuan.trade.api.TradeRecallApi.RecallProgressView;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 召回单（管理后台 #18 产品库与审核 / 召回单：创建、CPSC 编号、补救方式、已购买家触达进度与召回类售后统计；变更 iteration-5 #64–#72）。
 * 权限 product:review（与封禁同一权限点）。看板聚合三个模块：商品（召回单）、交易（触达进度）、售后（申请与完成）——各自 api，不跨表查询。
 */
@Tag(name = "admin-recall")
@RestController
@RequestMapping("/api/admin/v1/recalls")
class RecallAdminController {

    private final ProductRecallApi recalls;
    private final TradeRecallApi trade;
    private final AftersaleRecallApi aftersale;
    private final ProductAdminSupport support;

    RecallAdminController(
            ProductRecallApi recalls, TradeRecallApi trade, AftersaleRecallApi aftersale, ProductAdminSupport support) {
        this.recalls = recalls;
        this.trade = trade;
        this.aftersale = aftersale;
        this.support = support;
    }

    /**
     * @param productIds 按产品召回（产品封禁、全部 offer 下架）
     * @param offerIds 只召回指定 offer
     * @param requestId 幂等键（或请求头 Idempotency-Key）
     */
    record RecallOpenRequest(
            String requestId,
            List<String> productIds,
            List<String> offerIds,
            String title,
            String hazard,
            RecallRemedy remedy,
            String cpscRef,
            String noticeUrl,
            String noticeText) {}

    record RecallCloseRequest(Integer version) {}

    record RecallProductItem(String productId, String title, String mainImage) {}

    record RecallItem(
            String recallNo,
            String title,
            List<String> productIds,
            List<String> offerIds,
            String cpscRef,
            String hazard,
            RecallRemedy remedy,
            String noticeUrl,
            String noticeText,
            RecallStatus status,
            List<RecallProductItem> products,
            String createdBy,
            Instant createdAt,
            Instant closedAt,
            int version) {
        static RecallItem of(RecallView v) {
            return new RecallItem(
                    v.recallNo(),
                    v.title(),
                    strs(v.productIds()),
                    strs(v.offerIds()),
                    v.cpscRef(),
                    v.hazard(),
                    v.remedy(),
                    v.noticeUrl(),
                    v.noticeText(),
                    v.status(),
                    v.products().stream()
                            .map(p -> new RecallProductItem(String.valueOf(p.productId()), p.title(), p.mainImage()))
                            .toList(),
                    String.valueOf(v.createdBy()),
                    v.createdAt(),
                    v.closedAt(),
                    v.version());
        }
    }

    /**
     * 召回进度看板：触达（交易）、申请与完成（售后）。
     *
     * @param reachedBuyers 触达数（已发出召回通知的买家）
     * @param claimedLines 申请数（买家已领取补救的订单行）
     * @param completedLines 完成数（已退款 / 已补发 / 维修已转客服）
     */
    record RecallProgressItem(
            String noticeStatus,
            int scanRound,
            long affectedOrders,
            long affectedLines,
            long notifiedOrders,
            long reachedBuyers,
            long closedUnpaidOrders,
            Instant rescanAt,
            Instant lastRunAt,
            long eligibleLines,
            long autoRefundLines,
            long claimedLines,
            long completedLines) {
        static RecallProgressItem of(RecallProgressView p, RecallStatsView s) {
            return new RecallProgressItem(
                    p.status(),
                    p.scanRound(),
                    p.affectedOrders(),
                    p.affectedLines(),
                    p.notifiedOrders(),
                    p.notifiedBuyers(),
                    p.closedUnpaidOrders(),
                    p.rescanAt(),
                    p.lastRunAt(),
                    s.eligibleLines(),
                    s.autoRefundLines(),
                    s.claimedLines(),
                    s.completedLines());
        }
    }

    record RecallDetail(RecallItem recall, RecallProgressItem progress) {}

    record RecallOpenResponse(String recallNo) {}

    @Operation(summary = "发起召回：按产品（封禁产品与全部 offer）或按 offer；同一事务发 ProductRecallOpened")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    RecallOpenResponse open(
            @RequestBody RecallOpenRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        String requestId = req.requestId() != null && !req.requestId().isBlank() ? req.requestId() : idempotencyKey;
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.requestIdOrIdempotencyKeyIs"));
        }
        long op = support.operator(http);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("productIds", req.productIds() == null ? List.of() : req.productIds());
        detail.put("offerIds", req.offerIds() == null ? List.of() : req.offerIds());
        detail.put("remedy", req.remedy());
        detail.put("cpscRef", req.cpscRef());
        String no = support.audited(
                http,
                "product:recall:open",
                "RECALL",
                r -> r,
                detail,
                () -> recalls.openRecall(new OpenRecallCommand(
                        requestId,
                        req.productIds() == null ? List.of() : ids(req.productIds()),
                        req.offerIds() == null ? List.of() : ids(req.offerIds()),
                        req.title(),
                        req.hazard(),
                        req.remedy(),
                        req.cpscRef(),
                        req.noticeUrl(),
                        req.noticeText(),
                        op)));
        return new RecallOpenResponse(no);
    }

    @Operation(summary = "召回单列表")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @GetMapping
    PageResult<RecallItem> list(
            @RequestParam(required = false) RecallStatus status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return recalls.listRecalls(status, new PageQuery(page, size)).map(RecallItem::of);
    }

    @Operation(summary = "召回单详情与进度看板（触达数、申请数、完成数）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @GetMapping("/{recallNo}")
    RecallDetail detail(@PathVariable String recallNo) {
        RecallView v = recalls.getRecall(recallNo);
        return new RecallDetail(
                RecallItem.of(v), RecallProgressItem.of(trade.progress(recallNo), aftersale.stats(recallNo)));
    }

    @Operation(summary = "立即推进触达一轮（扫描已付款订单行并发送召回通知；与定时任务同一实现）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/{recallNo}/advance")
    RecallDetail advance(@PathVariable String recallNo, HttpServletRequest http) {
        RecallView v = recalls.getRecall(recallNo);
        support.audited(http, "product:recall:advance", "RECALL", recallNo, Map.of(), () -> {});
        return new RecallDetail(
                RecallItem.of(v), RecallProgressItem.of(trade.advance(recallNo), aftersale.stats(recallNo)));
    }

    @Operation(summary = "结束召回（公告标注已结束；已开放的召回售后资格不收回）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/{recallNo}/close")
    RecallItem close(@PathVariable String recallNo, @RequestBody RecallCloseRequest req, HttpServletRequest http) {
        if (req == null || req.version() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.versionRequired"));
        }
        long op = support.operator(http);
        return RecallItem.of(support.audited(
                http,
                "product:recall:close",
                "RECALL",
                r -> recallNo,
                Map.of("version", req.version()),
                () -> recalls.closeRecall(recallNo, req.version(), op)));
    }
}
