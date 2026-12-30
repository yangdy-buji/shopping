package com.yuanyuan.web.seller;

import com.yuanyuan.aftersale.api.ActorType;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleQueue;
import com.yuanyuan.aftersale.api.AftersaleSellerApi;
import com.yuanyuan.aftersale.api.AftersaleSellerApi.ApproveAftersaleCommand;
import com.yuanyuan.aftersale.api.AftersaleSellerApi.InspectCommand;
import com.yuanyuan.aftersale.api.AftersaleSellerApi.NegotiateCommand;
import com.yuanyuan.aftersale.api.AftersaleSellerApi.RefundPreviewQuery;
import com.yuanyuan.aftersale.api.AftersaleSellerApi.RefundPreviewView;
import com.yuanyuan.aftersale.api.AftersaleSellerApi.RejectAftersaleCommand;
import com.yuanyuan.aftersale.api.AftersaleSellerApi.SellerInitiateRefundCommand;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ItemAmount;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerPermissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 商家处理自己的售后单（变更 iteration-5 #1066）。风控标记与平台的内部备注不给商家看。 */
@Tag(name = "seller-aftersale")
@RestController
@RequestMapping("/api/seller/v1/aftersales")
@RequirePermission(SellerPermissions.AFTERSALE)
class SellerAftersaleController {

    private static final Set<ReturnMethod> SELLER_RETURN_METHODS =
            EnumSet.of(ReturnMethod.BUYER_SELF, ReturnMethod.RETURNLESS);

    private final AftersaleSellerApi aftersales;
    private final SellerAudit audit;
    private final TransactionTemplate tx;

    SellerAftersaleController(AftersaleSellerApi aftersales, SellerAudit audit, TransactionTemplate tx) {
        this.aftersales = aftersales;
        this.audit = audit;
        this.tx = tx;
    }

    // ---------------------------------------------------------------- 查询

    record SellerAftersaleRowJson(
            String aftersaleNo,
            String orderNo,
            AftersaleType type,
            AftersaleStatus status,
            String initiator,
            String reasonCode,
            SellerMoneyJson applyAmount,
            SellerMoneyJson refundTotal,
            String title,
            Instant createdAt,
            Instant deadline) {
        static SellerAftersaleRowJson of(AftersaleSummaryView v) {
            return new SellerAftersaleRowJson(
                    v.aftersaleNo(),
                    v.orderNo(),
                    v.type(),
                    v.status(),
                    v.initiator().name(),
                    v.reasonCode(),
                    SellerMoneyJson.of(v.applyAmount()),
                    SellerMoneyJson.of(v.refundTotal()),
                    v.firstItemTitle(),
                    v.createdAt(),
                    v.nodeDeadlineAt());
        }
    }

    record SellerAftersaleItemJson(
            String itemId,
            String title,
            String image,
            String quantity,
            SellerMoneyJson maxRefundable,
            SellerMoneyJson applyAmount,
            SellerMoneyJson approvedAmount) {}

    record SellerReturnJson(
            String method,
            String carrierCode,
            String trackingNo,
            Instant shipBy,
            Instant shippedAt,
            Instant signedAt,
            String inspectResult,
            String inspectRemark) {}

    record SellerAftersaleLogJson(
            String actor,
            String action,
            String content,
            SellerMoneyJson proposedAmount,
            List<String> evidenceUrls,
            Instant at) {}

    /** @param actions 当前能做的操作：APPROVE / REJECT / NEGOTIATE / INSPECT … */
    record SellerAftersaleDetailJson(
            SellerAftersaleRowJson summary,
            String responsibility,
            String description,
            List<SellerAftersaleItemJson> items,
            SellerMoneyJson refundFreight,
            SellerMoneyJson returnLabelFee,
            SellerReturnJson returnShipment,
            List<SellerAftersaleLogJson> timeline,
            List<String> actions) {}

    @Operation(operationId = "sellerAftersaleList", summary = "自己的售后单；queue = WAIT_INSPECT 等见售后队列")
    @GetMapping
    PageResult<SellerAftersaleRowJson> list(
            @RequestParam(required = false) String queue,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        AftersaleStatus s = SellerArguments.optionalEnum(AftersaleStatus.class, status);
        return aftersales
                .list(
                        SellerSessions.current(http).sellerId(),
                        new AftersaleListQuery(
                                s == null ? List.of() : List.of(s),
                                null,
                                SellerArguments.optionalEnum(AftersaleQueue.class, queue),
                                orderNo,
                                null,
                                null,
                                keyword,
                                new PageQuery(page, size)))
                .map(SellerAftersaleRowJson::of);
    }

    @Operation(operationId = "sellerAftersaleDetail", summary = "售后详情与协商记录")
    @GetMapping("/{aftersaleNo}")
    SellerAftersaleDetailJson detail(@PathVariable String aftersaleNo, HttpServletRequest http) {
        return json(aftersales.detail(SellerSessions.current(http).sellerId(), aftersaleNo));
    }

    private static SellerAftersaleDetailJson json(AftersaleDetailView d) {
        var r = d.returnShipment();
        return new SellerAftersaleDetailJson(
                SellerAftersaleRowJson.of(d.summary()),
                d.responsibility() == null ? null : d.responsibility().name(),
                d.description(),
                d.items().stream()
                        .map(i -> new SellerAftersaleItemJson(
                                String.valueOf(i.itemId()),
                                i.title(),
                                i.image(),
                                i.quantity().toString(),
                                SellerMoneyJson.of(i.maxRefundable()),
                                SellerMoneyJson.of(i.applyAmount()),
                                SellerMoneyJson.of(i.approvedAmount())))
                        .toList(),
                SellerMoneyJson.of(d.refundFreight()),
                SellerMoneyJson.of(d.returnLabelFee()),
                r == null
                        ? null
                        : new SellerReturnJson(
                                r.method().name(),
                                r.carrierCode(),
                                r.trackingNo(),
                                r.shipBy(),
                                r.shippedAt(),
                                r.signedAt(),
                                r.inspectResult() == null
                                        ? null
                                        : r.inspectResult().name(),
                                r.inspectRemark()),
                d.timeline().stream()
                        .map(l -> new SellerAftersaleLogJson(
                                l.actorType().name(),
                                l.action().name(),
                                // 系统记录的正文是内部说明（规则码、英文备注），不给商家看
                                l.actorType() == ActorType.SYSTEM ? null : l.content(),
                                SellerMoneyJson.of(l.proposedAmount()),
                                l.evidenceUrls(),
                                l.at()))
                        .toList(),
                d.actions());
    }

    record SellerItemAmountJson(String itemId, SellerMoneyJson amount) {}

    record SellerRefundPreviewRequest(List<SellerItemAmountJson> items, SellerMoneyJson refundFreight) {}

    record SellerRefundPreviewJson(
            SellerMoneyJson refundFreight,
            SellerMoneyJson freightBalance,
            SellerMoneyJson returnLabelFee,
            SellerMoneyJson refundTotal,
            List<String> violations,
            boolean valid) {}

    @Operation(operationId = "sellerRefundPreview", summary = "退款试算：不写入；valid = false 时看 violations")
    @PostMapping("/{aftersaleNo}/refund-preview")
    SellerRefundPreviewJson preview(
            @PathVariable String aftersaleNo, @RequestBody SellerRefundPreviewRequest req, HttpServletRequest http) {
        RefundPreviewView v = aftersales.previewRefund(new RefundPreviewQuery(
                SellerSessions.current(http).sellerId(),
                aftersaleNo,
                amounts(req.items()),
                SellerMoneyJson.toMoney(req.refundFreight())));
        return new SellerRefundPreviewJson(
                SellerMoneyJson.of(v.refundFreight()),
                SellerMoneyJson.of(v.freightBalance()),
                SellerMoneyJson.of(v.returnLabelFee()),
                SellerMoneyJson.of(v.refundTotal()),
                v.lines().stream()
                        .map(l -> l.violation())
                        .filter(x -> x != null && !x.isBlank())
                        .toList(),
                v.valid());
    }

    // ---------------------------------------------------------------- 处理

    record SellerAftersaleResultJson(
            String aftersaleNo, AftersaleStatus status, Instant deadline, List<String> actions) {}

    /**
     * @param returnMethod 退货退款必填：BUYER_SELF 买家自行寄回 / RETURNLESS 不用寄回。平台付费的退货面单不开放给商家选：面单费现在不向商家收
     */
    record SellerApproveRequest(List<SellerItemAmountJson> items, SellerMoneyJson refundFreight, String returnMethod) {}

    record SellerRejectRequest(String reason) {}

    record SellerNegotiateRequest(String message, SellerMoneyJson proposedAmount) {}

    /**
     * @param restockItemIds 回到可售库存的行
     * @param amounts 要调低退款的行
     */
    record SellerInspectRequest(
            String result, String remark, List<String> restockItemIds, List<SellerItemAmountJson> amounts) {}

    record SellerRefundItemJson(String itemId, String quantity) {}

    record SellerRefundRequest(
            String orderNo, List<SellerRefundItemJson> items, String reasonCode, String description) {}

    @Operation(operationId = "sellerAftersaleApprove", summary = "同意；可按行改金额、追加退运费")
    @PostMapping("/{aftersaleNo}/approve")
    SellerAftersaleResultJson approve(
            @PathVariable String aftersaleNo,
            @RequestBody SellerApproveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        ReturnMethod method = SellerArguments.optionalEnum(ReturnMethod.class, req.returnMethod());
        boolean returning =
                aftersales.detail(me.sellerId(), aftersaleNo).summary().type() == AftersaleType.RETURN_REFUND;
        if (returning ? !SELLER_RETURN_METHODS.contains(method) : method != null) {
            throw SellerArguments.invalid();
        }
        return run(
                http,
                "approve",
                aftersaleNo,
                () -> aftersales.approve(new ApproveAftersaleCommand(
                        SellerArguments.requestId(me.sellerId(), key),
                        me.sellerId(),
                        me.staffId(),
                        aftersaleNo,
                        amounts(req.items()),
                        SellerMoneyJson.toMoney(req.refundFreight()),
                        method,
                        null,
                        false)));
    }

    @Operation(operationId = "sellerAftersaleReject", summary = "拒绝；理由会给买家看")
    @PostMapping("/{aftersaleNo}/reject")
    SellerAftersaleResultJson reject(
            @PathVariable String aftersaleNo,
            @RequestBody SellerRejectRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        return run(
                http,
                "reject",
                aftersaleNo,
                () -> aftersales.reject(new RejectAftersaleCommand(
                        SellerArguments.requestId(me.sellerId(), key),
                        me.sellerId(),
                        me.staffId(),
                        aftersaleNo,
                        req.reason(),
                        List.of())));
    }

    @Operation(operationId = "sellerAftersaleNegotiate", summary = "给买家留言，可提出新的退款金额")
    @PostMapping("/{aftersaleNo}/negotiate")
    SellerAftersaleResultJson negotiate(
            @PathVariable String aftersaleNo,
            @RequestBody SellerNegotiateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        return run(
                http,
                "negotiate",
                aftersaleNo,
                () -> aftersales.negotiate(new NegotiateCommand(
                        SellerArguments.requestId(me.sellerId(), key),
                        me.sellerId(),
                        me.staffId(),
                        aftersaleNo,
                        req.message(),
                        SellerMoneyJson.toMoney(req.proposedAmount()),
                        false)));
    }

    @Operation(operationId = "sellerAftersaleInspect", summary = "收到退货后验收；MISMATCH = 寄回的不是原物")
    @PostMapping("/{aftersaleNo}/inspect")
    SellerAftersaleResultJson inspect(
            @PathVariable String aftersaleNo,
            @RequestBody SellerInspectRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        InspectResult result = SellerArguments.enumOf(InspectResult.class, req.result());
        Map<Long, Money> lowered = new HashMap<>();
        List<ItemAmount> changed = amounts(req.amounts());
        if (changed != null) {
            changed.forEach(a -> lowered.put(a.itemId(), a.amount()));
        }
        return run(
                http,
                "inspect",
                aftersaleNo,
                () -> aftersales.inspect(new InspectCommand(
                        SellerArguments.requestId(me.sellerId(), key),
                        me.sellerId(),
                        me.staffId(),
                        aftersaleNo,
                        result,
                        req.remark(),
                        List.of(),
                        req.restockItemIds() == null
                                ? List.of()
                                : req.restockItemIds().stream()
                                        .map(SellerArguments::id)
                                        .toList(),
                        Map.of(),
                        lowered.isEmpty() ? null : lowered)));
    }

    @Operation(operationId = "sellerRefund", summary = "缺货等发不了货时主动退款；只能退没发出的")
    @PostMapping("/refunds")
    SellerAftersaleResultJson refund(
            @RequestBody SellerRefundRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        if (req.items() == null || req.items().isEmpty()) {
            throw SellerArguments.invalid();
        }
        List<ItemApply> items = req.items().stream()
                .map(i -> new ItemApply(SellerArguments.id(i.itemId()), SellerArguments.quantity(i.quantity()), null))
                .toList();
        return run(
                http,
                "refund",
                req.orderNo(),
                () -> aftersales.initiateRefund(new SellerInitiateRefundCommand(
                        SellerArguments.requestId(me.sellerId(), key),
                        me.sellerId(),
                        me.staffId(),
                        req.orderNo(),
                        items,
                        req.reasonCode(),
                        req.description())));
    }

    private SellerAftersaleResultJson run(
            HttpServletRequest http, String action, String target, Supplier<AftersaleView> work) {
        AftersaleView v = tx.execute(st -> {
            AftersaleView r = work.get();
            audit.record(http, "merchant:aftersale:" + action, "AFTERSALE", target, Map.of());
            return r;
        });
        return new SellerAftersaleResultJson(v.aftersaleNo(), v.status(), v.nodeDeadlineAt(), v.actions());
    }

    /** 没填表示按申请金额；填了的行金额不能为空。 */
    private static List<ItemAmount> amounts(List<SellerItemAmountJson> in) {
        if (in == null || in.isEmpty()) {
            return null;
        }
        return in.stream()
                .map(a -> {
                    Money m = SellerMoneyJson.toMoney(a.amount());
                    if (m == null) {
                        throw SellerArguments.invalid();
                    }
                    return new ItemAmount(SellerArguments.id(a.itemId()), m);
                })
                .toList();
    }
}
