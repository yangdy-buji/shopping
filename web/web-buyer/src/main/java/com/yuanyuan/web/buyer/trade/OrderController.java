package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.OrderDetailView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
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
 * 买家订单（买家端“订单列表 / 订单详情 / 支付结果”）：只能看自己的订单（不属于本人返回 TRADE_ORDER_NOT_FOUND）；可执行操作由交易 OrderActionPolicy
 * 计算，原样透传。重新支付经交易编排（这里不编排资金链路）；支付结果页按父单查询，3DS 回跳后轮询。
 */
@Tag(name = "buyer-order")
@RestController
@RequestMapping("/api/buyer/v1/orders")
@BuyerOnly
class OrderController {

    private final BuyerOrderApi orders;
    private final PaymentApi payment;

    OrderController(BuyerOrderApi orders, PaymentApi payment) {
        this.orders = orders;
        this.payment = payment;
    }

    @Operation(summary = "订单列表（子单卡片，按创建时间倒序；前端按父单合并为一张订单卡片）")
    @GetMapping
    OrderResponses.OrderPageResponse list(
            @RequestParam(required = false) String tab,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        BuyerOrderTab t;
        try {
            t = tab == null || tab.isBlank() ? BuyerOrderTab.ALL : BuyerOrderTab.valueOf(tab);
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Tab is invalid.");
        }
        PageResult<BuyerOrderApi.OrderCardView> r = orders.list(userId, t, new PageQuery(page, Math.min(size, 50)));
        return new OrderResponses.OrderPageResponse(
                r.items().stream().map(OrderResponses.OrderCardResponse::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(summary = "订单详情（含可执行操作）")
    @GetMapping("/{orderNo}")
    OrderResponses.OrderDetailResponse detail(@PathVariable String orderNo, HttpServletRequest http) {
        return OrderResponses.OrderDetailResponse.of(
                orders.detail(Auth.buyer(http).accountId(), orderNo));
    }

    @Operation(summary = "取消待支付订单（按父单关闭全部子单；支付处理中 TRADE_PAYMENT_IN_PROGRESS）")
    @PostMapping("/{orderNo}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(
            @PathVariable String orderNo,
            @RequestBody(required = false) TradeRequests.CancelRequest req,
            HttpServletRequest http) {
        orders.cancel(Auth.buyer(http).accountId(), orderNo, req == null ? null : req.reason());
    }

    @Operation(summary = "重新支付待支付父单（不延长付款时限）；Idempotency-Key 复用支付尝试")
    @PostMapping("/parents/{parentOrderNo}/pay")
    OrderResponses.SubmitResponse pay(
            @PathVariable String parentOrderNo,
            @RequestBody TradeRequests.PayRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        CheckoutApi.SubmitOrderView v = orders.pay(new BuyerOrderApi.PayCommand(
                userId,
                parentOrderNo,
                req.paymentMethod() == null
                        ? null
                        : new CheckoutApi.PaymentMethodConfirmation(
                                req.paymentMethod().methodType(),
                                req.paymentMethod().confirmationRef()),
                req.captchaToken(),
                idempotencyKey,
                http.getRemoteAddr(),
                http.getSession(false) == null ? null : http.getSession(false).getId(),
                TradeWeb.deviceId(http)));
        return OrderResponses.SubmitResponse.of(v);
    }

    @Operation(summary = "支付结果（按父单）：SUCCEEDED / PROCESSING / FAILED / CLOSED，附各子单详情")
    @GetMapping("/parents/{parentOrderNo}/payment-result")
    OrderResponses.PaymentResultResponse paymentResult(@PathVariable String parentOrderNo, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        BuyerOrderApi.PayableView p = orders.checkPayable(userId, parentOrderNo);
        String status;
        String failReason = null;
        if ("PAID".equals(p.notPayableReason())) {
            status = "SUCCEEDED";
        } else if ("CLOSED".equals(p.notPayableReason()) || "DEADLINE_PASSED".equals(p.notPayableReason())) {
            status = "CLOSED";
        } else {
            status = "FAILED";
            try {
                PaymentApi.PayOrderView v = payment.queryByParentOrder(parentOrderNo);
                if (v.status() == com.yuanyuan.payment.api.PayOrderStatus.PAID) {
                    status = "PROCESSING"; // 支付已成功，订单推进中
                } else if (v.transactions() != null && !v.transactions().isEmpty()) {
                    PaymentApi.TxnView last = v.transactions().getLast();
                    status = last.status() == TxnStatus.SUCCEEDED
                                    || !last.status().isFinal()
                            ? "PROCESSING"
                            : "FAILED";
                    failReason =
                            last.failReason() == null ? null : last.failReason().name();
                }
            } catch (BizException e) {
                failReason = e.code();
            }
        }
        List<OrderResponses.OrderDetailResponse> subs = new ArrayList<>();
        for (BuyerOrderApi.OrderCardView c :
                orders.list(userId, BuyerOrderTab.ALL, new PageQuery(1, 50)).items()) {
            if (parentOrderNo.equals(c.parentOrderNo())) {
                OrderDetailView d = orders.detail(userId, c.orderNo());
                subs.add(OrderResponses.OrderDetailResponse.of(d));
            }
        }
        return new OrderResponses.PaymentResultResponse(
                status, parentOrderNo, OrderResponses.TradeMoney.of(p.amount()), p.payDeadline(), failReason, subs);
    }
}
