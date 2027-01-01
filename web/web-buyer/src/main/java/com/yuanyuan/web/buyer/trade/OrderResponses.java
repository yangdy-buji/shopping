package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.aftersale.api.OrderAftersaleProgress;
import com.yuanyuan.common.Money;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.LineView;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.web.buyer.site.StatusTexts;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 买家订单接口的响应体：id 与金额以字符串输出（金额 {amount, currency}）。 */
final class OrderResponses {

    private OrderResponses() {}

    record TradeMoney(String amount, String currency) {
        static TradeMoney of(Money m) {
            return m == null
                    ? null
                    : new TradeMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /** reason 由调用方按请求 Locale 解析（ActionView 的 reasonKey，提示文案 I18N 第二阶段 · 交易 iteration-4 #290）。 */
    record ActionResponse(String code, boolean enabled, String reason, Instant deadline) {
        static ActionResponse of(ActionView a, Function<ActionView, String> reasons) {
            return new ActionResponse(a.code(), a.enabled(), reasons.apply(a), a.deadline());
        }
    }

    /** 服务行的工单状态（迭代 6 切片 6A）。 */
    record ServiceLineStatus(String workOrderNo, String status, String appointmentText) {}

    record LineResponse(
            String itemId,
            String itemType,
            String parentItemId,
            String offerId,
            String productId,
            String title,
            String image,
            List<String> saleAttrs,
            Map<String, String> extAttrs,
            TradeMoney unitPrice,
            String quantity,
            TradeMoney itemAmount,
            TradeMoney discount,
            TradeMoney payAmount,
            String aftersaleStatus,
            ServiceLineStatus service,
            String refundedQuantity) {
        /** refundedQuantity：该行已退件数（买家端行上 “{n} refunded”，变更 iteration-5 #742）。 */
        static LineResponse of(LineView l) {
            return new LineResponse(
                    String.valueOf(l.itemId()),
                    l.itemType().name(),
                    l.parentItemId() == null ? null : String.valueOf(l.parentItemId()),
                    String.valueOf(l.offerId()),
                    String.valueOf(l.productId()),
                    l.title(),
                    l.image(),
                    l.saleAttrs().stream().map(SaleAttr::value).toList(),
                    l.extAttrs(),
                    TradeMoney.of(l.unitPrice()),
                    l.quantity().toString(),
                    TradeMoney.of(l.itemAmount()),
                    TradeMoney.of(l.discount()),
                    TradeMoney.of(l.payAmount()),
                    l.aftersaleStatus() == null ? null : l.aftersaleStatus().name(),
                    l.service() == null
                            ? null
                            : new ServiceLineStatus(
                                    l.service().workOrderNo(),
                                    l.service().status(),
                                    l.service().appointmentText()),
                    l.refundedQuantity() == null ? "0" : l.refundedQuantity().toString());
        }
    }

    record PriceResponse(
            TradeMoney itemAmount,
            TradeMoney orderPromo,
            TradeMoney coupon,
            TradeMoney freight,
            TradeMoney shippingDiscount,
            TradeMoney tax,
            TradeMoney regulatoryFee,
            TradeMoney payAmount,
            TradeMoney saved) {
        static PriceResponse of(PriceBreakdownView p) {
            return p == null
                    ? null
                    : new PriceResponse(
                            TradeMoney.of(p.itemAmount()),
                            TradeMoney.of(p.orderPromo()),
                            TradeMoney.of(p.coupon()),
                            TradeMoney.of(p.freight()),
                            TradeMoney.of(p.shippingDiscount()),
                            TradeMoney.of(p.tax()),
                            TradeMoney.of(p.regulatoryFee()),
                            TradeMoney.of(p.payAmount()),
                            TradeMoney.of(p.saved()));
        }
    }

    record ReceiverResponse(
            String name,
            String phone,
            String line1,
            String line2,
            String city,
            String state,
            String zip,
            String country,
            String district,
            String regionCode) {
        static ReceiverResponse of(ReceiverSnapshot r) {
            return r == null
                    ? null
                    : new ReceiverResponse(
                            r.name(),
                            r.phone(),
                            r.line1(),
                            r.line2(),
                            r.city(),
                            r.state(),
                            r.zip(),
                            r.country(),
                            r.district(),
                            r.regionCode());
        }
    }

    /** @param text 展示文案，语言跟站点走（中国站中文，cn-#130）；label 是固定英文标签，客户端按它判断节点 */
    record TimelineResponse(String label, Instant at, String text) {}

    record OrderCardResponse(
            String orderNo,
            String parentOrderNo,
            String status,
            String statusText,
            List<LineResponse> lines,
            TradeMoney payAmount,
            List<ActionResponse> actions,
            Instant createdAt,
            String bizCode,
            LogisticsSummary logistics,
            String subText,
            boolean cancelRequested,
            int parentOrderCount,
            TradeMoney parentPayAmount) {
        static OrderCardResponse of(BuyerOrderApi.OrderCardView c, Function<ActionView, String> reasons) {
            return of(c, reasons, null);
        }

        static OrderCardResponse of(
                BuyerOrderApi.OrderCardView c, Function<ActionView, String> reasons, LogisticsSummary logistics) {
            return new OrderCardResponse(
                    c.orderNo(),
                    c.parentOrderNo(),
                    c.status().name(),
                    c.statusText(),
                    c.lines().stream().map(LineResponse::of).toList(),
                    TradeMoney.of(c.payAmount()),
                    c.actions().stream().map(a -> ActionResponse.of(a, reasons)).toList(),
                    c.createdAt(),
                    c.bizCode(),
                    logistics,
                    c.subText(),
                    c.cancelRequested(),
                    c.parentOrderCount(),
                    TradeMoney.of(c.parentPayAmount()));
        }
    }

    /**
     * 订单卡片上的物流摘要（小程序审计 S3，cn-#60）：只给已发货（SHIPPED）的子单。包裹数不含已作废的；最新一条轨迹取全部包裹里时间最晚的，
     * 还没有轨迹时 latest* 为空；承运商与运单号取第一个包裹。详细轨迹仍走 {@code GET /orders/{orderNo}/tracking}。
     */
    record LogisticsSummary(
            int packageCount,
            String carrierName,
            String trackingNo,
            String latestStatus,
            String latestText,
            Instant latestAt) {
        static LogisticsSummary of(List<BuyerFulfillmentApi.PackageTrackingView> packages) {
            if (packages == null || packages.isEmpty()) {
                return null;
            }
            BuyerFulfillmentApi.PackageTrackingView first = packages.get(0);
            BuyerFulfillmentApi.TrackingEventView latest = packages.stream()
                    .flatMap(p -> p.events().stream())
                    .filter(e -> e.eventTime() != null)
                    .max(java.util.Comparator.comparing(BuyerFulfillmentApi.TrackingEventView::eventTime))
                    .orElse(null);
            return new LogisticsSummary(
                    packages.size(),
                    first.carrierName(),
                    first.trackingNo(),
                    latest == null ? null : latest.status().name(),
                    latest == null ? null : latest.description(),
                    latest == null ? null : latest.eventTime());
        }
    }

    record OrderPageResponse(List<OrderCardResponse> items, long total, int page, int size) {}

    record OrderDetailResponse(
            String orderNo,
            String parentOrderNo,
            String status,
            String statusText,
            String subText,
            List<TimelineResponse> timeline,
            ReceiverResponse receiver,
            List<LineResponse> lines,
            PriceResponse price,
            String paymentMethodBrief,
            Instant payDeadline,
            Instant createdAt,
            Instant paidAt,
            String closeReason,
            List<ActionResponse> actions,
            TradeMoney refundedAmount,
            String progress,
            boolean returningToSender,
            String bizCode,
            int parentOrderCount,
            TradeMoney parentPayAmount,
            PickupResponses.PickupInfoResponse pickup,
            boolean selfOperated,
            InstantResponses.InstantInfoResponse instant) {
        static OrderDetailResponse of(OrderDetailView d, Function<ActionView, String> reasons) {
            return of(d, reasons, java.util.Optional.empty(), List.of(), null, null, true);
        }

        /**
         * @param aftersale 售后给出的进行中进度（{@code AftersaleQueryApi.orderProgress}）
         * @param entries 售后给出的入口（{@code AftersaleQueryApi.orderEntries}），并在交易的动作之后
         * @param pickup 门店自提的备货与取货信息（cn-#144）；其他订单为 null
         * @param instant 同城即时配送的进度（cn-#170）；其他订单、没付款与已关闭的为 null
         * @param selfOperated 下单时是自营或联营（iteration-5 #1073）
         */
        static OrderDetailResponse of(
                OrderDetailView d,
                Function<ActionView, String> reasons,
                java.util.Optional<OrderAftersaleProgress> aftersale,
                List<ActionView> entries,
                PickupResponses.PickupInfoResponse pickup,
                InstantResponses.InstantInfoResponse instant,
                boolean selfOperated) {
            return new OrderDetailResponse(
                    d.orderNo(),
                    d.parentOrderNo(),
                    d.status().name(),
                    d.statusText(),
                    d.subText(),
                    d.timeline().stream()
                            .map(t -> new TimelineResponse(t.label(), t.at(), StatusTexts.timeline(t.label())))
                            .toList(),
                    ReceiverResponse.of(d.receiver()),
                    d.lines().stream().map(LineResponse::of).toList(),
                    PriceResponse.of(d.price()),
                    d.paymentMethodBrief(),
                    d.payDeadline(),
                    d.createdAt(),
                    d.paidAt(),
                    d.closeReason() == null ? null : d.closeReason().name(),
                    java.util.stream.Stream.concat(d.actions().stream(), entries.stream())
                            .map(a -> ActionResponse.of(a, reasons))
                            .toList(),
                    TradeMoney.of(d.refundedAmount()),
                    buyerProgress(d, aftersale),
                    d.returningToSender(),
                    d.bizCode(),
                    d.parentOrderCount(),
                    TradeMoney.of(d.parentPayAmount()),
                    pickup,
                    selfOperated,
                    instant);
        }
    }

    /** 买家订单详情的进行中进度（变更 iteration-5 #743）：退款中优先，其次取消处理中（售后拦截中或交易已记取消请求）。 */
    enum BuyerOrderProgress {
        CANCELLATION_IN_PROGRESS,
        REFUND_IN_PROGRESS
    }

    /** 判定只转述：售后 orderProgress（退款中 / 拦截中）与交易 cancelRequested，接口层不另起规则。 */
    static String buyerProgress(OrderDetailView d, java.util.Optional<OrderAftersaleProgress> aftersale) {
        if (aftersale.isPresent() && aftersale.get() == OrderAftersaleProgress.REFUND_IN_PROGRESS) {
            return BuyerOrderProgress.REFUND_IN_PROGRESS.name();
        }
        if (aftersale.isPresent() || d.cancelRequested()) {
            return BuyerOrderProgress.CANCELLATION_IN_PROGRESS.name();
        }
        return null;
    }

    /**
     * 提交 / 重新支付的结果。payableToken 不下发给浏览器（只在服务端编排使用）。nextActionClientSecret 只在 3DS（CLIENT_SECRET）时有值；
     * nextAction 为通用的下一步动作（type = CLIENT_SECRET / WECHAT_JSAPI / QR_CODE，中国站 C3-1c，cn-#31）。
     */
    record SubmitResponse(
            String parentOrderNo,
            List<String> orderNos,
            TradeMoney payAmount,
            Instant payDeadline,
            String payNo,
            String paymentStatus,
            String nextActionClientSecret,
            String failReason,
            NextAction nextAction) {
        static SubmitResponse of(CheckoutApi.SubmitOrderView v) {
            if (v == null) {
                return null;
            }
            String type = v.nextActionClientSecret() == null
                    ? null
                    : v.nextActionType() == null ? "CLIENT_SECRET" : v.nextActionType();
            return new SubmitResponse(
                    v.parentOrderNo(),
                    v.orderNos(),
                    TradeMoney.of(v.payAmount()),
                    v.payDeadline(),
                    v.payNo(),
                    v.paymentStatus(),
                    "CLIENT_SECRET".equals(type) ? v.nextActionClientSecret() : null,
                    v.failReason(),
                    type == null ? null : new NextAction(type, v.nextActionClientSecret()));
        }
    }

    /** 下一步动作：CLIENT_SECRET（Stripe handleNextAction）、WECHAT_JSAPI（wx.requestPayment 参数包 JSON）、QR_CODE（微信扫码链接）。 */
    record NextAction(String type, String value) {}

    record SubmitResultResponse(String status, String parentOrderNo, SubmitResponse order, String abortReason) {}

    /**
     * 支付结果页：status = SUCCEEDED（已支付）/ PROCESSING（处理中，前端轮询）/ FAILED（可在时限内重新支付）/ CLOSED（已关闭）。
     */
    record PaymentResultResponse(
            String status,
            String parentOrderNo,
            TradeMoney payAmount,
            Instant payDeadline,
            String failReason,
            List<OrderDetailResponse> orders) {}
}
