package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.DelayLinkView;
import com.yuanyuan.fulfillment.api.DelayResponse;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * FTC 延迟通知的免登录回复（邮件签名链接，变更 iteration-5 #172）：GET 只读（邮件扫描器会预取），POST 才生效。
 * 判定与登录态同一套（DelayResponsePolicy）；响应不含收件人、地址等个人信息，no-store；按 IP 与令牌限频。
 */
@Tag(name = "buyer-tracking")
@RestController
@RequestMapping("/api/buyer/v1/delay-responses")
@PublicEndpoint
class DelayResponseController {

    private final BuyerFulfillmentApi fulfillment;
    private final PublicRateLimiter limiter;

    DelayResponseController(BuyerFulfillmentApi fulfillment, PublicRateLimiter limiter) {
        this.fulfillment = fulfillment;
        this.limiter = limiter;
    }

    record DelayLinkLineResponse(String title, String quantity) {}

    record DelayLinkResponse(
            String orderNo,
            int seq,
            LocalDate originalShipBy,
            LocalDate newShipBy,
            boolean consentRequired,
            Instant consentDeadlineAt,
            boolean respondable,
            boolean canCancel,
            String outcome,
            List<DelayLinkLineResponse> lines) {
        static DelayLinkResponse of(DelayLinkView v) {
            var n = v.notice();
            return new DelayLinkResponse(
                    v.orderNo(),
                    n.seq(),
                    n.originalShipBy(),
                    n.newShipBy(),
                    n.consentRequired(),
                    n.consentDeadlineAt(),
                    n.respondable(),
                    n.canCancel(),
                    n.outcome().name(),
                    v.lines().stream()
                            .map(l -> new DelayLinkLineResponse(
                                    l.title(), l.quantity().stripTrailingZeros().toPlainString()))
                            .toList());
        }
    }

    /** response：CONSENT（同意等待）/ CANCEL（取消并全额退款）。 */
    record DelayLinkRespondRequest(String token, String response) {}

    @Operation(operationId = "delayResponseByToken", summary = "邮件链接查看延迟通知（只读，免登录）")
    @GetMapping
    ResponseEntity<DelayLinkResponse> view(@RequestParam String token, HttpServletRequest http) {
        limiter.check(PublicRateLimiter.DELAY_LINK, http.getRemoteAddr(), token);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(DelayLinkResponse.of(fulfillment.delayNoticeByToken(token)));
    }

    @Operation(operationId = "respondDelayByToken", summary = "邮件链接回复延迟通知（免登录；判定同登录态）")
    @PostMapping
    ResponseEntity<DelayLinkResponse> respond(@RequestBody DelayLinkRespondRequest req, HttpServletRequest http) {
        limiter.check(PublicRateLimiter.DELAY_LINK, http.getRemoteAddr(), req.token());
        DelayResponse response;
        try {
            response = DelayResponse.valueOf(req.response());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.responseMustBeCONSENTOr"));
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(DelayLinkResponse.of(fulfillment.respondDelayNoticeByToken(req.token(), response)));
    }
}
