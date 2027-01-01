package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.TradeError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
    private final ShopMessages messages;
    private final AftersaleQueryApi aftersales;
    private final com.yuanyuan.web.buyer.auth.WechatPayer wechatPayer;

    private final org.springframework.beans.factory.ObjectProvider<com.yuanyuan.fulfillment.api.BuyerFulfillmentApi>
            fulfillment;
    private final org.springframework.beans.factory.ObjectProvider<com.yuanyuan.product.api.CustomerReviewApi> reviews;
    private final org.springframework.beans.factory.ObjectProvider<com.yuanyuan.fulfillment.api.BuyerPickupApi> pickups;

    private final org.springframework.beans.factory.ObjectProvider<com.yuanyuan.fulfillment.api.BuyerInstantApi>
            instants;

    OrderController(
            BuyerOrderApi orders,
            PaymentApi payment,
            ShopMessages messages,
            AftersaleQueryApi aftersales,
            com.yuanyuan.web.buyer.auth.WechatPayer wechatPayer,
            org.springframework.beans.factory.ObjectProvider<com.yuanyuan.product.api.CustomerReviewApi> reviews,
            org.springframework.beans.factory.ObjectProvider<com.yuanyuan.fulfillment.api.BuyerFulfillmentApi>
                    fulfillment,
            org.springframework.beans.factory.ObjectProvider<com.yuanyuan.fulfillment.api.BuyerPickupApi> pickups,
            org.springframework.beans.factory.ObjectProvider<com.yuanyuan.fulfillment.api.BuyerInstantApi> instants) {
        this.instants = instants;
        this.pickups = pickups;
        this.reviews = reviews;
        this.fulfillment = fulfillment;
        this.wechatPayer = wechatPayer;
        this.orders = orders;
        this.payment = payment;
        this.messages = messages;
        this.aftersales = aftersales;
    }

    /** 子单详情：先经交易按本人取详情（不属于本人 TRADE_ORDER_NOT_FOUND），再取售后的进行中进度（变更 iteration-5 #743）与售后入口（#1048）。 */
    OrderResponses.OrderDetailResponse detailOf(long userId, String orderNo) {
        OrderDetailView d = orders.detail(userId, orderNo);
        return OrderResponses.OrderDetailResponse.of(
                d,
                this::reason,
                aftersales.orderProgress(d.orderNo()),
                aftersaleEntries(d),
                pickupOf(userId, d),
                instantOf(userId, d),
                !orders.marketplace(userId, d.parentOrderNo()));
    }

    /** 即时配送的进度（cn-#170）；没付款与已关闭的不给。 */
    private InstantResponses.InstantInfoResponse instantOf(long userId, OrderDetailView d) {
        com.yuanyuan.fulfillment.api.BuyerInstantApi api = instants.getIfAvailable();
        return !d.instant() || api == null || d.status() == OrderStatus.WAIT_PAY || d.status() == OrderStatus.CLOSED
                ? null
                : InstantResponses.InstantInfoResponse.of(api.info(userId, d.orderNo()));
    }

    private PickupResponses.PickupInfoResponse pickupOf(long userId, OrderDetailView d) {
        com.yuanyuan.fulfillment.api.BuyerPickupApi api = pickups.getIfAvailable();
        return d.pickupStoreId() == null || api == null
                ? null
                : PickupResponses.PickupInfoResponse.of(api.info(userId, d.orderNo(), d.pickupStoreId()));
    }

    /** 售后入口只在发货后有；包裹退回途中只留“查看售后进度”，由系统按退回流程退款，不让买家重复申请（变更 iteration-5 #1048）。 */
    private List<ActionView> aftersaleEntries(OrderDetailView d) {
        if (d.status() != OrderStatus.SHIPPED && d.status() != OrderStatus.COMPLETED) {
            return List.of();
        }
        return aftersales.orderEntries(d.orderNo()).stream()
                .filter(a -> !d.returningToSender() || a.code().startsWith(OrderActionCodes.VIEW_RETURN + ":"))
                .toList();
    }

    /** 可执行操作的不可用原因按请求 Locale 解析（reasonKey → 自带英文；没有 key 时原样返回，可用的动作 reason 为 null）。 */
    String reason(ActionView a) {
        if (a.reasonKey() == null) {
            return a.reason();
        }
        return messages.text(a.reasonKey(), a.reasonArgs(), a.reason(), ShopMessages.currentLocale());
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
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.tabIsInvalid"));
        }
        PageResult<BuyerOrderApi.OrderCardView> r = orders.list(userId, t, new PageQuery(page, Math.min(size, 50)));
        return new OrderResponses.OrderPageResponse(
                r.items().stream()
                        .map(c -> OrderResponses.OrderCardResponse.of(c, this::reason, logistics(userId, c)))
                        .toList(),
                r.total(),
                r.page(),
                r.size());
    }

    /**
     * 各页签的子单数。toReview 是待评价的商品行数（小程序审计 S2，cn-#58）：与 {@code GET /reviews/pending} 同一来源，
     * 只数还没评价过的行（已评价、可追评的不算），评价模块不可用时为 0。
     */
    record OrderCountsResponse(
            long waitPay,
            long waitShip,
            long shipped,
            long completed,
            long aftersale,
            long toReview,
            long aftersaleInProgress) {}

    @Operation(summary = "各页签的订单数量（子单数，判定与订单列表页签相同；个人中心角标与小程序订单页签，cn-#56）")
    @GetMapping("/counts")
    OrderCountsResponse counts(HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        BuyerOrderApi.OrderCounts c = orders.counts(userId);
        return new OrderCountsResponse(
                c.waitPay(),
                c.waitShip(),
                c.shipped(),
                c.completed(),
                c.aftersale(),
                toReview(userId),
                c.aftersaleInProgress());
    }

    /** 已发货子单的物流摘要（cn-#60）；履约模块不可用或查询失败为空，不影响列表。 */
    private OrderResponses.LogisticsSummary logistics(long userId, BuyerOrderApi.OrderCardView c) {
        if (c.status() != com.yuanyuan.trade.api.OrderStatus.SHIPPED) {
            return null;
        }
        com.yuanyuan.fulfillment.api.BuyerFulfillmentApi f = fulfillment.getIfAvailable();
        if (f == null) {
            return null;
        }
        try {
            return OrderResponses.LogisticsSummary.of(f.getTracking(userId, c.orderNo()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    long toReview(long userId) {
        com.yuanyuan.product.api.CustomerReviewApi r = reviews.getIfAvailable();
        if (r == null) {
            return 0;
        }
        List<com.yuanyuan.product.api.CustomerReviewApi.EligibleItemView> pending = r.pendingToReview(userId).stream()
                .filter(e -> e.reviewedReviewId() == null)
                .toList();
        java.util.Set<String> deleted = orders.deletedOrderNos(
                userId, pending.stream().map(e -> e.orderNo()).toList());
        return pending.stream().filter(e -> !deleted.contains(e.orderNo())).count();
    }

    @Operation(summary = "订单详情（含可执行操作）")
    @GetMapping("/{orderNo}")
    OrderResponses.OrderDetailResponse detail(@PathVariable String orderNo, HttpServletRequest http) {
        return detailOf(Auth.buyer(http).accountId(), orderNo);
    }

    @Operation(
            summary = "取消订单：待支付按父单关闭全部子单（支付处理中 TRADE_PAYMENT_IN_PROGRESS）；已付款未出库的子单发起取消请求"
                    + "（冷静期内一键取消，之后申请取消，售后拦截后退款；已出库 TRADE_CANCEL_NOT_ALLOWED）")
    @PostMapping("/{orderNo}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(
            @PathVariable String orderNo,
            @RequestBody(required = false) TradeRequests.CancelRequest req,
            HttpServletRequest http) {
        orders.cancel(Auth.buyer(http).accountId(), orderNo, req == null ? null : req.reason());
    }

    @Operation(
            summary = "确认收货（中国站，C4-1a，cn-#40）：已发货的子单由买家完成，返回最新详情；售后、退款或纠纷处理中 TRADE_ACTION_NOT_ALLOWED，"
                    + "已完成的直接返回。美国站没有这个动作（订单动作里不出现，调用 TRADE_ACTION_NOT_ALLOWED）")
    @PostMapping("/{orderNo}/confirm-receipt")
    OrderResponses.OrderDetailResponse confirmReceipt(@PathVariable String orderNo, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        orders.confirmReceipt(userId, orderNo);
        return detailOf(userId, orderNo);
    }

    /** @param deletedAt 首次删除时间，重复删除返回同一时间 */
    record DeletedOrderResponse(String orderNo, java.time.Instant deletedAt) {}

    @Operation(
            summary = "删除订单（按子单）：已完成或已取消的订单从买家侧隐藏，不能恢复，交易数据保留；重复删除返回成功。"
                    + "待付款、待发货、待收货，或售后、拒付处理中 TRADE_ACTION_NOT_ALLOWED；不属于本人 TRADE_ORDER_NOT_FOUND（iteration-5 #1057）")
    @PostMapping("/{orderNo}/delete")
    DeletedOrderResponse deleteOrder(@PathVariable String orderNo, HttpServletRequest http) {
        BuyerOrderApi.DeletedOrderView v = orders.delete(Auth.buyer(http).accountId(), orderNo);
        return new DeletedOrderResponse(v.orderNo(), v.deletedAt());
    }

    /** @param remainingOrderNos 还不能删、仍然可见的子单；为空表示整张卡已删除 */
    record DeletedParentOrderResponse(
            String parentOrderNo, List<String> deletedOrderNos, List<String> remainingOrderNos) {}

    @Operation(
            summary =
                    "删除整张订单卡片（按父单）：一次删掉该父单下全部能删的子单，规则同按子单删除；"
                            + "还不能删的（未完成、售后或拒付处理中）保留，在 remainingOrderNos 返回。一个都不能删时 TRADE_ACTION_NOT_ALLOWED；重复删除返回成功；不属于本人 TRADE_ORDER_NOT_FOUND（iteration-5 #1057）")
    @PostMapping("/parents/{parentOrderNo}/delete")
    DeletedParentOrderResponse deleteParentOrder(@PathVariable String parentOrderNo, HttpServletRequest http) {
        BuyerOrderApi.DeletedParentOrderView v =
                orders.deleteByParent(Auth.buyer(http).accountId(), parentOrderNo);
        return new DeletedParentOrderResponse(v.parentOrderNo(), v.deletedOrderNos(), v.remainingOrderNos());
    }

    record RebuyResponse(int added, List<String> unavailableTitles) {}

    @Operation(summary = "再次购买：把该订单仍在售的商品按当前价加入购物车（赠品与服务不加回）；加不进的商品返回标题（iteration-4 #335）")
    @PostMapping("/{orderNo}/rebuy")
    RebuyResponse rebuy(@PathVariable String orderNo, HttpServletRequest http) {
        BuyerOrderApi.RebuyView v = orders.rebuy(Auth.buyer(http).accountId(), orderNo);
        return new RebuyResponse(v.added(), v.unavailableTitles());
    }

    record ReceiptOrderResponse(
            String orderNo,
            String status,
            List<OrderResponses.LineResponse> lines,
            OrderResponses.PriceResponse price,
            OrderResponses.TradeMoney refunded) {}

    record ReceiptResponse(
            String receiptNo,
            int revision,
            String parentOrderNo,
            java.time.Instant orderedAt,
            java.time.Instant paidAt,
            String paymentMethodBrief,
            boolean giftOrder,
            OrderResponses.ReceiverResponse shipTo,
            List<ReceiptOrderResponse> orders,
            OrderResponses.PriceResponse totals,
            OrderResponses.TradeMoney refunded) {}

    @Operation(summary = "收据（父单维度，付款后可用；按订单快照即时生成，含已退款；买家端渲染为可打印页，iteration-4 #335）")
    @GetMapping("/parents/{parentOrderNo}/receipt")
    ResponseEntity<ReceiptResponse> receipt(@PathVariable String parentOrderNo, HttpServletRequest http) {
        BuyerOrderApi.ReceiptView r = orders.receipt(Auth.buyer(http).accountId(), parentOrderNo);
        return ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(new ReceiptResponse(
                        r.receiptNo(),
                        r.revision(),
                        r.parentOrderNo(),
                        r.orderedAt(),
                        r.paidAt(),
                        r.paymentMethodBrief(),
                        r.giftOrder(),
                        r.shipTo() == null ? null : OrderResponses.ReceiverResponse.of(r.shipTo()),
                        r.orders().stream()
                                .map(o -> new ReceiptOrderResponse(
                                        o.orderNo(),
                                        o.status().name(),
                                        o.lines().stream()
                                                .map(OrderResponses.LineResponse::of)
                                                .toList(),
                                        OrderResponses.PriceResponse.of(o.price()),
                                        OrderResponses.TradeMoney.of(o.refunded())))
                                .toList(),
                        r.totals() == null ? null : OrderResponses.PriceResponse.of(r.totals()),
                        OrderResponses.TradeMoney.of(r.refunded())));
    }

    record FeeDiffResponse(String orderNo, OrderResponses.TradeMoney freightDiff, OrderResponses.TradeMoney taxDiff) {}

    /**
     * @param reasonCode 不可改原因：OUTBOUND / LIMIT_REACHED / FEE_INCREASED / UNDELIVERABLE / AFTERSALE_IN_PROGRESS / NOT_MODIFIABLE
     * @param addressVersion 当前地址版本，确认修改时原样带回
     */
    record AddressChangePreviewResponse(
            boolean modifiable,
            String reasonCode,
            List<FeeDiffResponse> diffs,
            OrderResponses.TradeMoney refundAmount,
            String newLatestDelivery,
            int addressVersion,
            int remainingChanges) {}

    record AddressChangeRequest(String addressId, Integer expectedVersion, String challengeToken) {}

    record AddressChangeResponse(
            String changeNo, int addressVersion, OrderResponses.TradeMoney refundAmount, String refundNo) {}

    @Operation(summary = "付款后改收货地址试算（父单维度：是否可改、按子单运费与税差额、应退差额、新的预计送达）")
    @GetMapping("/parents/{parentOrderNo}/address-change/preview")
    AddressChangePreviewResponse previewAddressChange(
            @PathVariable String parentOrderNo, @RequestParam String addressId, HttpServletRequest http) {
        BuyerOrderApi.AddressChangePreview v =
                orders.previewAddressChange(Auth.buyer(http).accountId(), parentOrderNo, id(addressId));
        return new AddressChangePreviewResponse(
                v.modifiable(),
                v.reasonCode(),
                v.diffs().stream()
                        .map(d -> new FeeDiffResponse(
                                d.orderNo(),
                                OrderResponses.TradeMoney.of(d.freightDiff()),
                                OrderResponses.TradeMoney.of(d.taxDiff())))
                        .toList(),
                OrderResponses.TradeMoney.of(v.refundAmount()),
                v.newLatestDelivery() == null ? null : v.newLatestDelivery().toString(),
                v.addressVersion(),
                v.remainingChanges());
    }

    @Operation(summary = "付款后改收货地址（Idempotency-Key 幂等；版本冲突 TRADE_ADDRESS_VERSION_CONFLICT；差额退款结果异步）")
    @PostMapping("/parents/{parentOrderNo}/address-change")
    AddressChangeResponse changeAddress(
            @PathVariable String parentOrderNo,
            @RequestBody AddressChangeRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        if (req == null || req.expectedVersion() == null || req.addressId() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.addressIdAndExpectedVersionAreRequired"));
        }
        long userId = Auth.buyer(http).accountId();
        String requestId = idempotencyKey == null || idempotencyKey.isBlank()
                ? java.util.UUID.randomUUID().toString()
                : idempotencyKey.trim();
        BuyerOrderApi.AddressChangeResult r = orders.changeAddress(new BuyerOrderApi.ChangeAddressCommand(
                userId + ":" + requestId,
                userId,
                parentOrderNo,
                id(req.addressId()),
                req.expectedVersion(),
                req.challengeToken(),
                http.getRemoteAddr(),
                TradeWeb.deviceId(http)));
        return new AddressChangeResponse(
                r.changeNo(), r.addressVersion(), OrderResponses.TradeMoney.of(r.refundAmount()), r.refundNo());
    }

    /** 支付结果页状态（响应字段仍为字符串）：SUCCEEDED 已支付、PROCESSING 处理中（前端轮询）、FAILED 可重试、CLOSED 已关单。 */
    enum PaymentResultStatus {
        SUCCEEDED,
        PROCESSING,
        FAILED,
        CLOSED
    }

    /**
     * 父单下的子单号：交易按父单直接取（{@link BuyerOrderApi#subOrderNos}，同时校验父单归属）。曾翻买家订单列表（最多 20 页 × 50 条）
     * 找相邻的子单，结果页每 2 秒轮询一次，订单多的买家每次轮询都要扫上千张子单（全局 review 2026-12-13，变更 iteration-5 #1001）。
     */
    List<String> subOrderNos(long userId, String parentOrderNo) {
        return orders.subOrderNos(userId, parentOrderNo);
    }

    private static long id(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.idIsInvalid"));
        }
    }

    /** @param orderNos 未删除的子单号，至少一个 */
    record OrderOfPaymentResponse(String parentOrderNo, List<String> orderNos) {}

    @Operation(
            summary = "按支付流水号取本人的订单（cn-#124）：微信“小程序购物订单”打开小程序时只带商户订单号，"
                    + "用它换成父单号与子单号再打开详情；查不到、不属于本人或已全部删除 TRADE_ORDER_NOT_FOUND")
    @GetMapping("/by-payment/{txnNo}")
    OrderOfPaymentResponse byPayment(@PathVariable String txnNo, HttpServletRequest http) {
        String parent =
                payment.parentOrderNoOfTxn(txnNo).orElseThrow(() -> new BizException(TradeError.TRADE_ORDER_NOT_FOUND));
        List<String> subs = subOrderNos(Auth.buyer(http).accountId(), parent);
        if (subs.isEmpty()) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return new OrderOfPaymentResponse(parent, subs);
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
                        : wechatPayer.enrich(req.paymentMethod().toConfirmation(), userId, http),
                req.captchaToken(),
                idempotencyKey,
                http.getRemoteAddr(),
                http.getSession(false) == null ? null : http.getSession(false).getId(),
                TradeWeb.deviceId(http)));
        return OrderResponses.SubmitResponse.of(v);
    }

    @Operation(
            operationId = "orderRepayPayPalOrder",
            summary = "重新支付选 PayPal：按父单应付金额建 PayPal 订单，买家批准后带订单号调 /pay（methodType = PAYPAL）")
    @PostMapping("/parents/{parentOrderNo}/paypal-order")
    CheckoutController.PayPalOrderResponse repayPayPalOrder(
            @PathVariable String parentOrderNo, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        return CheckoutController.PayPalOrderResponse.of(orders.createPayPalOrder(userId, parentOrderNo));
    }

    @Operation(
            summary = "支付结果（按父单）：SUCCEEDED / PROCESSING / FAILED / CLOSED，附各子单详情；"
                    + "sync=true 时对微信支付等待买家操作的尝试先向渠道查一次（cn-#31）")
    @GetMapping("/parents/{parentOrderNo}/payment-result")
    OrderResponses.PaymentResultResponse paymentResult(
            @PathVariable String parentOrderNo,
            @RequestParam(value = "sync", required = false, defaultValue = "false") boolean sync,
            HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        BuyerOrderApi.PayableView p = orders.checkPayable(userId, parentOrderNo);
        PaymentResultStatus status;
        String failReason = null;
        if ("PAID".equals(p.notPayableReason())) {
            status = PaymentResultStatus.SUCCEEDED;
        } else if ("CLOSED".equals(p.notPayableReason()) || "DEADLINE_PASSED".equals(p.notPayableReason())) {
            status = PaymentResultStatus.CLOSED;
        } else {
            status = PaymentResultStatus.FAILED;
            try {
                PaymentApi.PayOrderView v =
                        sync ? payment.syncByParentOrder(parentOrderNo) : payment.queryByParentOrder(parentOrderNo);
                if (v.status() == com.yuanyuan.payment.api.PayOrderStatus.PAID) {
                    status = PaymentResultStatus.PROCESSING; // 支付已成功，订单推进中
                } else if (v.transactions() != null && !v.transactions().isEmpty()) {
                    PaymentApi.TxnView last = v.transactions().getLast();
                    // 最后一笔交易成功或仍在途（3DS 回跳后 webhook 未到）按处理中，前端继续轮询
                    status = last.status() == TxnStatus.SUCCEEDED
                                    || !last.status().isFinal()
                            ? PaymentResultStatus.PROCESSING
                            : PaymentResultStatus.FAILED;
                    failReason =
                            last.failReason() == null ? null : last.failReason().name();
                }
            } catch (BizException e) {
                failReason = e.code();
            }
        }
        List<OrderResponses.OrderDetailResponse> subs = subOrderNos(userId, parentOrderNo).stream()
                .map(no -> detailOf(userId, no))
                .toList();
        return new OrderResponses.PaymentResultResponse(
                status.name(),
                parentOrderNo,
                OrderResponses.TradeMoney.of(p.amount()),
                p.payDeadline(),
                failReason,
                subs);
    }
}
