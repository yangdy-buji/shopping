package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.DelayNoticeView;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.PackageTrackingView;
import com.yuanyuan.fulfillment.api.DelayResponse;
import com.yuanyuan.trade.api.BuyerOrderApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家端物流（买家端 #11 订单详情按包裹展示运单号与物流、#12 物流详情）与 FTC 延迟通知回复（同意等待 / 取消并全额退款）。
 * orderNo 为子单号；先经交易校验订单属于本人，不存在或不属于本人 404 TRADE_ORDER_NOT_FOUND（与订单详情、收据、取消一致；
 * staging 走查 SEC2-1，变更 iteration-5 #792），履约侧仍按买家过滤。
 */
@Tag(name = "buyer-tracking")
@RestController
@RequestMapping("/api/buyer/v1/orders/{orderNo}")
@BuyerOnly
class TrackingController {

    private final BuyerFulfillmentApi fulfillment;
    private final BuyerOrderApi orders;

    TrackingController(BuyerFulfillmentApi fulfillment, BuyerOrderApi orders) {
        this.fulfillment = fulfillment;
        this.orders = orders;
    }

    record TrackingEventResponse(Instant eventTime, String status, String description, String location) {}

    record PackageTrackingResponse(
            String packageNo,
            String carrierCode,
            String carrierName,
            String serviceLevel,
            String trackingNo,
            String trackingUrl,
            String trackStatus,
            LocalDate estimatedDelivery,
            Instant shippedAt,
            Instant deliveredAt,
            List<String> itemIds,
            List<TrackingEventResponse> events) {
        static PackageTrackingResponse of(PackageTrackingView v) {
            return new PackageTrackingResponse(
                    v.packageNo(),
                    v.carrierCode(),
                    v.carrierName(),
                    v.serviceLevel(),
                    v.trackingNo(),
                    v.trackingUrl(),
                    v.trackStatus().name(),
                    v.estimatedDelivery(),
                    v.shippedAt(),
                    v.deliveredAt(),
                    v.itemIds().stream().map(String::valueOf).toList(),
                    v.events().stream()
                            .map(e -> new TrackingEventResponse(
                                    e.eventTime(), e.status().name(), e.description(), e.location()))
                            .toList());
        }
    }

    @Operation(summary = "子单的包裹与物流轨迹（逐包裹）")
    @GetMapping("/tracking")
    List<PackageTrackingResponse> tracking(@PathVariable String orderNo, HttpServletRequest http) {
        long buyerId = Auth.buyer(http).accountId();
        orders.requireOwned(buyerId, orderNo);
        return fulfillment.getTracking(buyerId, orderNo).stream()
                .map(PackageTrackingResponse::of)
                .toList();
    }

    record DelayNoticeResponse(
            String deliveryNo,
            int seq,
            LocalDate originalShipBy,
            LocalDate newShipBy,
            boolean consentRequired,
            Instant consentDeadlineAt,
            Instant sentAt,
            String response,
            Instant respondedAt,
            boolean respondable,
            boolean canCancel,
            String outcome) {
        static DelayNoticeResponse of(DelayNoticeView n) {
            return new DelayNoticeResponse(
                    n.deliveryNo(),
                    n.seq(),
                    n.originalShipBy(),
                    n.newShipBy(),
                    n.consentRequired(),
                    n.consentDeadlineAt(),
                    n.sentAt(),
                    n.response() == null ? null : n.response().name(),
                    n.respondedAt(),
                    n.respondable(),
                    n.canCancel(),
                    n.outcome().name());
        }
    }

    @Operation(summary = "发货延迟通知（FTC），含是否可回复")
    @GetMapping("/delay-notices")
    List<DelayNoticeResponse> delayNotices(@PathVariable String orderNo, HttpServletRequest http) {
        long buyerId = Auth.buyer(http).accountId();
        orders.requireOwned(buyerId, orderNo);
        return fulfillment.listDelayNotices(buyerId, orderNo).stream()
                .map(DelayNoticeResponse::of)
                .toList();
    }

    /** response：CONSENT（同意等待）/ CANCEL（取消并全额退款）。 */
    record DelayRespondRequest(String deliveryNo, int seq, String response) {}

    @Operation(summary = "回复延迟通知（同意须在截止前且未回复；发货前都可取消；重复同一回复幂等）")
    @PostMapping("/delay-notices/respond")
    DelayNoticeResponse respond(
            @PathVariable String orderNo, @RequestBody DelayRespondRequest req, HttpServletRequest http) {
        DelayResponse response;
        try {
            response = DelayResponse.valueOf(req.response());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.responseMustBeCONSENTOr"));
        }
        return DelayNoticeResponse.of(fulfillment.respondDelayNotice(new BuyerFulfillmentApi.RespondDelayCommand(
                Auth.buyer(http).accountId(), req.deliveryNo(), req.seq(), response)));
    }
}
