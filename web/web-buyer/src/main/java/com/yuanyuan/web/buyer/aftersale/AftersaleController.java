package com.yuanyuan.web.buyer.aftersale;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.GiftChoice;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AftersaleResult;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.DetailResponse;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.EligibilityResponse;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.EscalateResponse;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.LabelResponse;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.PageResponse;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.UploadResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家售后（买家端“申请售后”“售后详情”、订单详情的“没收到包裹”）：只能操作自己的售后单（不属于本人返回 AFTERSALE_NOT_FOUND）；
 * 可执行动作由售后 AftersaleActionPolicy 计算，原样透传。写接口幂等键：请求头 Idempotency-Key（或请求体 requestId）。
 * 付款后取消不在这里，走 /orders/{orderNo}/cancel（交易发 OrderCancelRequested，售后建系统单）。
 */
@Tag(name = "buyer-aftersale")
@RestController
@RequestMapping("/api/buyer/v1/aftersales")
@BuyerOnly
class AftersaleController {

    private static final Set<String> EVIDENCE_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "video/mp4");
    private static final long MAX_EVIDENCE_BYTES = 20L * 1024 * 1024;

    private final AftersaleBuyerApi aftersale;
    private final ObjectProvider<ObjectStorage> storage;

    AftersaleController(AftersaleBuyerApi aftersale, ObjectProvider<ObjectStorage> storage) {
        this.aftersale = aftersale;
        this.storage = storage;
    }

    record MoneyInput(String amount, String currency) {
        Money toMoney() {
            return amount == null ? null : Money.usd(amount);
        }
    }

    record ItemInput(String itemId, String quantity, MoneyInput amount) {
        ItemApply toApply() {
            return new ItemApply(
                    Long.parseLong(itemId),
                    quantity == null || quantity.isBlank() ? null : Quantity.of(quantity),
                    amount == null ? null : amount.toMoney());
        }
    }

    record GiftChoiceInput(String giftItemId, String handling) {}

    record ApplyRequest(
            String requestId,
            String orderNo,
            String type,
            List<ItemInput> items,
            List<GiftChoiceInput> giftChoices,
            String reasonCode,
            String description,
            List<String> evidenceFileKeys,
            String returnMethod) {}

    record NotReceivedRequest(
            String requestId,
            String orderNo,
            List<ItemInput> items,
            Boolean preferReship,
            String description,
            List<String> evidenceFileKeys) {}

    record ModifyRequest(
            String requestId,
            List<ItemInput> items,
            List<GiftChoiceInput> giftChoices,
            String reasonCode,
            String description,
            List<String> evidenceFileKeys) {}

    record ReturnShipmentRequest(String requestId, String carrierCode, String trackingNo) {}

    record EscalateRequest(String requestId, String reason) {}

    record UploadRequest(String contentType, Long contentLength) {}

    @Operation(summary = "订单行可申请的售后类型、原因、可退上限、退货方式与须退赠品（只读）")
    @GetMapping("/eligibility")
    EligibilityResponse eligibility(
            @RequestParam String orderNo, @RequestParam String itemId, HttpServletRequest http) {
        return EligibilityResponse.of(aftersale.checkEligibility(
                new AftersaleBuyerApi.EligibilityQuery(buyer(http), orderNo, parseId(itemId))));
    }

    @Operation(summary = "申请售后（政策内自动批准并给出退货方式；政策外转客服审核）")
    @PostMapping
    AftersaleResult apply(
            @RequestBody ApplyRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return AftersaleResult.of(aftersale.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                requestId(key, req.requestId()),
                buyer(http),
                req.orderNo(),
                enumOf(AftersaleType.class, req.type()),
                items(req.items()),
                gifts(req.giftChoices()),
                req.reasonCode(),
                req.description(),
                req.evidenceFileKeys(),
                req.returnMethod() == null ? null : enumOf(ReturnMethod.class, req.returnMethod()))));
    }

    @Operation(summary = "没收到包裹（签收 48 小时后或过承诺送达上限才可申请；低风险自动退款或补发，其余转客服）")
    @PostMapping("/not-received")
    AftersaleResult notReceived(
            @RequestBody NotReceivedRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return AftersaleResult.of(aftersale.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                requestId(key, req.requestId()),
                buyer(http),
                req.orderNo(),
                req.items() == null ? List.of() : items(req.items()),
                Boolean.TRUE.equals(req.preferReship()),
                req.description(),
                req.evidenceFileKeys())));
    }

    @Operation(summary = "我的售后单")
    @GetMapping
    PageResponse list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        List<AftersaleStatus> statuses =
                status == null || status.isBlank() ? List.of() : List.of(enumOf(AftersaleStatus.class, status));
        return PageResponse.of(aftersale.list(
                buyer(http),
                new AftersaleListQuery(
                        statuses, null, null, orderNo, null, null, null, new PageQuery(page, Math.min(size, 50)))));
    }

    @Operation(summary = "售后详情（进度时间线、退货方式与标签、退款金额）")
    @GetMapping("/{aftersaleNo}")
    DetailResponse detail(@PathVariable String aftersaleNo, HttpServletRequest http) {
        return DetailResponse.of(aftersale.detail(buyer(http), aftersaleNo));
    }

    @Operation(summary = "撤销（待审核、待寄回、已拒绝时；作废未使用的退货面单）")
    @PostMapping("/{aftersaleNo}/cancel")
    AftersaleResult cancel(
            @PathVariable String aftersaleNo,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return AftersaleResult.of(aftersale.cancel(
                new AftersaleBuyerApi.CancelAftersaleCommand(requestId(key, null), buyer(http), aftersaleNo)));
    }

    @Operation(summary = "修改（待审核时）或被拒后修改重提")
    @PostMapping("/{aftersaleNo}/modify")
    AftersaleResult modify(
            @PathVariable String aftersaleNo,
            @RequestBody ModifyRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return AftersaleResult.of(aftersale.modify(new AftersaleBuyerApi.ModifyAftersaleCommand(
                requestId(key, req.requestId()),
                buyer(http),
                aftersaleNo,
                req.items() == null ? List.of() : items(req.items()),
                gifts(req.giftChoices()),
                req.reasonCode(),
                req.description(),
                req.evidenceFileKeys())));
    }

    @Operation(summary = "自寄退货：填写运单号（运费自理）")
    @PostMapping("/{aftersaleNo}/return-shipment")
    AftersaleResult returnShipment(
            @PathVariable String aftersaleNo, @RequestBody ReturnShipmentRequest req, HttpServletRequest http) {
        return AftersaleResult.of(aftersale.submitReturnShipment(new AftersaleBuyerApi.SubmitReturnShipmentCommand(
                req.requestId(), buyer(http), aftersaleNo, req.carrierCode(), req.trackingNo())));
    }

    @Operation(summary = "退货标签（预付面单 / 二维码）；还没生成时即时生成，没有面单返回空")
    @GetMapping("/{aftersaleNo}/return-label")
    LabelResponse label(@PathVariable String aftersaleNo, HttpServletRequest http) {
        return LabelResponse.of(aftersale.getReturnLabel(buyer(http), aftersaleNo));
    }

    @Operation(summary = "联系客服（对处理结果有异议）：建客服工单，返回工单号")
    @PostMapping("/{aftersaleNo}/escalate")
    EscalateResponse escalate(
            @PathVariable String aftersaleNo,
            @RequestBody(required = false) EscalateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return new EscalateResponse(aftersale.escalate(new AftersaleBuyerApi.EscalateCommand(
                requestId(key, req == null ? null : req.requestId()),
                buyer(http),
                aftersaleNo,
                req == null ? null : req.reason())));
    }

    @Operation(summary = "上传凭证：签发对象存储预签名 PUT（照片或视频，≤ 20MB），申请时提交返回的 fileKey")
    @PostMapping("/evidence-uploads")
    UploadResponse upload(@RequestBody UploadRequest req, HttpServletRequest http) {
        if (req == null
                || req.contentType() == null
                || !EVIDENCE_TYPES.contains(req.contentType())
                || req.contentLength() == null
                || req.contentLength() <= 0
                || req.contentLength() > MAX_EVIDENCE_BYTES) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Unsupported file.");
        }
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Uploads are not available.");
        }
        String ext = switch (req.contentType()) {
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "video/mp4" -> ".mp4";
            default -> ".jpg";
        };
        LocalDate d = LocalDate.now();
        String key = "aftersale/" + d.getYear() + "/" + d.getMonthValue() + "/" + buyer(http) + "-" + UUID.randomUUID()
                + ext;
        ObjectStorage.PresignedPut put =
                st.presignPut(key, req.contentType(), req.contentLength(), Duration.ofMinutes(10));
        return new UploadResponse(key, put.url(), put.expiresAt());
    }

    // ---------------------------------------------------------------- 工具

    private static long buyer(HttpServletRequest http) {
        return Auth.buyer(http).accountId();
    }

    static String requestId(String header, String body) {
        if (header != null && !header.isBlank()) {
            return header;
        }
        return body != null && !body.isBlank() ? body : UUID.randomUUID().toString();
    }

    static List<ItemApply> items(List<ItemInput> in) {
        if (in == null || in.isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Please choose at least one item.");
        }
        try {
            return in.stream().map(ItemInput::toApply).toList();
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Items are invalid.");
        }
    }

    static List<GiftChoice> gifts(List<GiftChoiceInput> in) {
        if (in == null) {
            return List.of();
        }
        return in.stream()
                .map(g -> new GiftChoice(parseId(g.giftItemId()), enumOf(GiftHandling.class, g.handling())))
                .toList();
    }

    static long parseId(String v) {
        try {
            return Long.parseLong(v);
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Id is invalid.");
        }
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String v) {
        try {
            return Enum.valueOf(type, v);
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, type.getSimpleName() + " is invalid.");
        }
    }
}
