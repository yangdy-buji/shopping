package com.yuanyuan.web.buyer.aftersale;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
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
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsDetail;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsEligibility;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsEscalate;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsLabel;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsPage;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsResult;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsReturnAddress;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsUpload;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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
    private final com.yuanyuan.trade.api.BuyerOrderApi orders;
    private final BuyerFulfillmentApi fulfillment;
    private final com.yuanyuan.user.api.BuyerApi buyers;
    private final SellerOnboardingApi sellers;

    AftersaleController(
            AftersaleBuyerApi aftersale,
            ObjectProvider<ObjectStorage> storage,
            com.yuanyuan.trade.api.BuyerOrderApi orders,
            BuyerFulfillmentApi fulfillment,
            com.yuanyuan.user.api.BuyerApi buyers,
            SellerOnboardingApi sellers) {
        this.sellers = sellers;
        this.buyers = buyers;
        this.aftersale = aftersale;
        this.storage = storage;
        this.orders = orders;
        this.fulfillment = fulfillment;
    }

    record AfsMoneyInput(String amount, String currency) {
        Money toMoney() {
            return amount == null ? null : Money.of(amount, SiteContext.currency());
        }
    }

    /** @param uses 服务券退几次（虚拟商品，为空 = 全部剩余；迭代 5 切片 5A） */
    record AfsItemInput(String itemId, String quantity, AfsMoneyInput amount, Integer uses) {
        ItemApply toApply() {
            return new ItemApply(
                    Long.parseLong(itemId),
                    quantity == null || quantity.isBlank() ? null : Quantity.of(quantity),
                    amount == null ? null : amount.toMoney(),
                    uses);
        }
    }

    record AfsGiftChoiceInput(String giftItemId, String handling) {}

    record AfsApplyRequest(
            String requestId,
            String orderNo,
            String type,
            List<AfsItemInput> items,
            List<AfsGiftChoiceInput> giftChoices,
            String reasonCode,
            String description,
            List<String> evidenceFileKeys,
            String returnMethod,
            String pickupAddressId) {}

    record AfsNotReceivedRequest(
            String requestId,
            String orderNo,
            List<AfsItemInput> items,
            Boolean preferReship,
            String description,
            List<String> evidenceFileKeys) {}

    record AfsModifyRequest(
            String requestId,
            List<AfsItemInput> items,
            List<AfsGiftChoiceInput> giftChoices,
            String reasonCode,
            String description,
            List<String> evidenceFileKeys) {}

    record AfsReturnShipmentRequest(String requestId, String carrierCode, String trackingNo) {}

    record AfsEscalateRequest(String requestId, String reason) {}

    record AfsUploadRequest(String contentType, Long contentLength) {}

    @Operation(summary = "订单行可申请的售后类型、原因、可退上限、退货方式与须退赠品（只读）")
    @GetMapping("/eligibility")
    AfsEligibility eligibility(@RequestParam String orderNo, @RequestParam String itemId, HttpServletRequest http) {
        orders.requireNotDeleted(buyer(http), orderNo);
        return AfsEligibility.of(aftersale.checkEligibility(
                new AftersaleBuyerApi.EligibilityQuery(buyer(http), orderNo, parseId(itemId))));
    }

    @Operation(summary = "申请售后（政策内自动批准并给出退货方式；政策外转客服审核）")
    @PostMapping
    AfsResult apply(
            @RequestBody AfsApplyRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        orders.requireNotDeleted(buyer(http), req.orderNo());
        return AfsResult.of(aftersale.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                requestId(key, req.requestId()),
                buyer(http),
                req.orderNo(),
                enumOf(AftersaleType.class, req.type()),
                items(req.items()),
                gifts(req.giftChoices()),
                req.reasonCode(),
                req.description(),
                evidenceKeys(req.evidenceFileKeys(), buyer(http)),
                req.returnMethod() == null ? null : enumOf(ReturnMethod.class, req.returnMethod()),
                req.pickupAddressId() == null || req.pickupAddressId().isBlank()
                        ? null
                        : RedeliveryController.address(
                                buyers, buyer(http), req.pickupAddressId(), "aftersale.returnPickupAddressRequired"))));
    }

    @Operation(summary = "没收到包裹（签收 48 小时后或过承诺送达上限才可申请；低风险自动退款或补发，其余转客服）")
    @PostMapping("/not-received")
    AfsResult notReceived(
            @RequestBody AfsNotReceivedRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        orders.requireNotDeleted(buyer(http), req.orderNo());
        return AfsResult.of(aftersale.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                requestId(key, req.requestId()),
                buyer(http),
                req.orderNo(),
                req.items() == null ? List.of() : items(req.items()),
                Boolean.TRUE.equals(req.preferReship()),
                req.description(),
                evidenceKeys(req.evidenceFileKeys(), buyer(http)))));
    }

    @Operation(summary = "我的售后单")
    @GetMapping
    AfsPage list(
            @Parameter(description = "售后状态，可多选：重复参数或逗号分隔（如 status=REFUNDING,REFUNDED）；空为全部")
                    @RequestParam(required = false)
                    List<String> status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        List<AftersaleStatus> statuses = statuses(status);
        return AfsPage.of(aftersale.list(
                buyer(http),
                new AftersaleListQuery(
                        statuses, null, null, orderNo, null, null, null, new PageQuery(page, Math.min(size, 50)))));
    }

    @Operation(summary = "售后详情（进度时间线、退货方式与标签、退款金额）")
    @GetMapping("/{aftersaleNo}")
    AfsDetail detail(@PathVariable String aftersaleNo, HttpServletRequest http) {
        long userId = buyer(http);
        AftersaleDetailView d = aftersale.detail(userId, aftersaleNo);
        return AfsDetail.of(d, refundTo(userId, d.summary().orderNo()), carrierNames(d), returnAddress(d));
    }

    /** 商家的商品寄到商家资料里的退货地址；自营的寄到退货仓（iteration-5 #1074）。 */
    private AfsReturnAddress returnAddress(AftersaleDetailView d) {
        AfsReturnAddress warehouse = AfsReturnAddress.of(d.returnAddress());
        return warehouse == null
                ? null
                : sellers.returnAddress(d.summary().sellerId())
                        .map(AfsReturnAddress::of)
                        .orElse(warehouse);
    }

    /** 退款去向（原路退回）：订单的付款方式摘要；查不到时为空，不影响详情。 */
    private String refundTo(long userId, String orderNo) {
        try {
            return orderNo == null
                    ? null
                    : orders.detailIncludingDeleted(userId, orderNo).paymentMethodBrief();
        } catch (BizException e) {
            return null;
        }
    }

    /** 退货承运商编码对应的中文 / 英文名称（同买家自寄可选的快递公司字典）；没有退货物流时不查。 */
    private Map<String, String> carrierNames(AftersaleDetailView d) {
        if (d.returnShipment() == null || d.returnShipment().carrierCode() == null) {
            return Map.of();
        }
        return fulfillment.listCarriers().stream()
                .collect(Collectors.toMap(
                        BuyerFulfillmentApi.CarrierView::carrierCode,
                        BuyerFulfillmentApi.CarrierView::name,
                        (a, b) -> a));
    }

    @Operation(summary = "撤销（待审核、待寄回、已拒绝时；作废未使用的退货面单）")
    @PostMapping("/{aftersaleNo}/cancel")
    AfsResult cancel(
            @PathVariable String aftersaleNo,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return AfsResult.of(aftersale.cancel(
                new AftersaleBuyerApi.CancelAftersaleCommand(requestId(key, null), buyer(http), aftersaleNo)));
    }

    @Operation(summary = "修改（待审核时）或被拒后修改重提")
    @PostMapping("/{aftersaleNo}/modify")
    AfsResult modify(
            @PathVariable String aftersaleNo,
            @RequestBody AfsModifyRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return AfsResult.of(aftersale.modify(new AftersaleBuyerApi.ModifyAftersaleCommand(
                requestId(key, req.requestId()),
                buyer(http),
                aftersaleNo,
                req.items() == null ? List.of() : items(req.items()),
                gifts(req.giftChoices()),
                req.reasonCode(),
                req.description(),
                evidenceKeys(req.evidenceFileKeys(), buyer(http)))));
    }

    @Operation(summary = "自寄退货：填写运单号（运费自理）")
    @PostMapping("/{aftersaleNo}/return-shipment")
    AfsResult returnShipment(
            @PathVariable String aftersaleNo, @RequestBody AfsReturnShipmentRequest req, HttpServletRequest http) {
        return AfsResult.of(aftersale.submitReturnShipment(new AftersaleBuyerApi.SubmitReturnShipmentCommand(
                req.requestId(), buyer(http), aftersaleNo, req.carrierCode(), req.trackingNo())));
    }

    @Operation(summary = "退货标签（预付面单 / 二维码）；还没生成时即时生成，没有面单返回空")
    @GetMapping("/{aftersaleNo}/return-label")
    AfsLabel label(@PathVariable String aftersaleNo, HttpServletRequest http) {
        return AfsLabel.of(aftersale.getReturnLabel(buyer(http), aftersaleNo));
    }

    @Operation(summary = "联系客服（对处理结果有异议）：建客服工单，返回工单号")
    @PostMapping("/{aftersaleNo}/escalate")
    AfsEscalate escalate(
            @PathVariable String aftersaleNo,
            @RequestBody(required = false) AfsEscalateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return new AfsEscalate(aftersale.escalate(new AftersaleBuyerApi.EscalateCommand(
                requestId(key, req == null ? null : req.requestId()),
                buyer(http),
                aftersaleNo,
                req == null ? null : req.reason())));
    }

    @Operation(summary = "上传凭证：签发对象存储预签名 PUT（照片或视频，≤ 20MB），申请时提交返回的 fileKey")
    @PostMapping("/evidence-uploads")
    AfsUpload upload(@RequestBody AfsUploadRequest req, HttpServletRequest http) {
        if (req == null
                || req.contentType() == null
                || !EVIDENCE_TYPES.contains(req.contentType())
                || req.contentLength() == null
                || req.contentLength() <= 0
                || req.contentLength() > MAX_EVIDENCE_BYTES) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.unsupportedFile"));
        }
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.uploadsAreNotAvailable"));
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
        return new AfsUpload(key, put.url(), put.expiresAt());
    }

    // ---------------------------------------------------------------- 工具

    /** 一次最多附 9 个凭证（照片或视频）。 */
    static final int MAX_EVIDENCE_FILES = 9;

    /**
     * 凭证文件键只接受本接口为当前买家签发的格式（aftersale/年/月/{买家 id}-{uuid}.{扩展名}）：防止引用他人上传的凭证或任意对象键
     * （迭代 4 安全自查 S-03：原先原样保存买家提交的任意字符串，后台按 publicUrl 展示）。
     */
    static List<String> evidenceKeys(List<String> keys, long buyerId) {
        if (keys == null || keys.isEmpty()) {
            return keys;
        }
        if (keys.size() > MAX_EVIDENCE_FILES) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.tooManyFiles"));
        }
        java.util.regex.Pattern own = java.util.regex.Pattern.compile("aftersale/\\d{4}/\\d{1,2}/" + buyerId
                + "-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|png|webp|mp4)");
        for (String k : keys) {
            if (k == null || !own.matcher(k).matches()) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.invalidEvidenceFile"));
            }
        }
        return keys;
    }

    private static long buyer(HttpServletRequest http) {
        return Auth.buyer(http).accountId();
    }

    static String requestId(String header, String body) {
        if (header != null && !header.isBlank()) {
            return header;
        }
        return body != null && !body.isBlank() ? body : UUID.randomUUID().toString();
    }

    static List<ItemApply> items(List<AfsItemInput> in) {
        if (in == null || in.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.pleaseChooseAtLeastOne"));
        }
        try {
            return in.stream().map(AfsItemInput::toApply).toList();
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.itemsAreInvalid"));
        }
    }

    static List<GiftChoice> gifts(List<AfsGiftChoiceInput> in) {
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
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.idIsInvalid"));
        }
    }

    /** 多个状态（小程序审计 S2，cn-#58）：重复参数与逗号分隔都收，去空去重；任一个不认识 400。 */
    static List<AftersaleStatus> statuses(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        java.util.LinkedHashSet<AftersaleStatus> out = new java.util.LinkedHashSet<>();
        for (String r : raw) {
            if (r == null) {
                continue;
            }
            for (String v : r.split(",")) {
                if (!v.isBlank()) {
                    out.add(enumOf(AftersaleStatus.class, v.trim()));
                }
            }
        }
        return List.copyOf(out);
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String v) {
        try {
            return Enum.valueOf(type, v);
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.fieldInvalid", type.getSimpleName()));
        }
    }
}
