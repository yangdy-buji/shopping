package com.yuanyuan.channel.logistics.api;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 同城即时配送渠道（中国站，cn-#170；设计 24 页 §6）：经即时配送接入包（契约 {@code shop-spi-instant}，首个包快递鸟）询价、叫骑手、取消、查单。
 * 骑手状态靠推送，验签后发布 {@code ChannelInstantDeliveryEvent}；推送可能乱序、重复或丢失，调用方拿不准时用 {@link #query} 核对。
 *
 * <p>渠道错误不抛异常，按各结果里的枚举返回。叫骑手的结果为 {@link Dispatched.Result#UNKNOWN} 时可能已经有骑手在路上，
 * 不得换配送单号重叫，等推送或人工核对。坐标一律 GCJ-02。
 */
public interface InstantDeliveryApi {

    /** 本站绑定了即时配送服务商且凭证齐全。不访问服务商，结算页可以直接调用。 */
    boolean ready();

    /** 询价（预估，实际运费以推送或查单的 {@link Delivery#cost()} 为准）。 */
    Quotes quote(Parcel parcel, List<String> couriers);

    /** 叫骑手。 */
    Dispatched dispatch(DispatchCommand command);

    /** 取消前试算：能不能取消、违约金多少，不改变配送单。 */
    Cancelled previewCancel(CancelCommand command);

    /** 取消。已经取消的视为成功。 */
    Cancelled cancel(CancelCommand command);

    /** 按服务商单号查当前情况（含骑手姓名、电话与位置，只用于展示，不得写日志、事件）。 */
    Lookup query(String providerOrderNo);

    /** 一个停靠点：取货门店或收货人。 */
    record Stop(PostalAddress address, BigDecimal longitude, BigDecimal latitude) {
        public Stop {
            Objects.requireNonNull(address, "address");
        }

        @Override
        public String toString() {
            return "Stop[address=" + address + ", point=***]";
        }
    }

    record Item(String name, int quantity, Money unitPrice) {}

    /**
     * 要送的货。
     *
     * @param pickupAt 预约取货时间，为空表示立即
     * @param storeRef 取货门店在服务商处的编号，没建档为空
     */
    record Parcel(Stop from, Stop to, List<Item> items, BigDecimal weightKg, Instant pickupAt, String storeRef) {
        public Parcel {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            items = List.copyOf(items);
        }
    }

    /**
     * 叫骑手。
     *
     * @param deliveryNo 平台配送单号（1–50 位字母、数字、连字符、下划线），一次性使用
     * @param courier 运力标准码（来自询价结果）
     * @param quoteRef 询价结果里的报价凭据，可空
     * @param pickupCode 骑手到店报的 4 位取件码，可空
     */
    record DispatchCommand(
            String deliveryNo, Parcel parcel, String courier, String quoteRef, String pickupCode, String remark) {}

    /**
     * @param by BUYER / PLATFORM / MERCHANT
     * @param reason CHANGED_MIND / WRONG_INFO / RIDER_REQUEST / OUT_OF_STOCK / TOO_SLOW / NO_RIDER / OTHER
     */
    record CancelCommand(String providerOrderNo, By by, CancelReason reason, String note) {}

    enum By {
        BUYER,
        PLATFORM,
        MERCHANT
    }

    enum CancelReason {
        CHANGED_MIND,
        WRONG_INFO,
        RIDER_REQUEST,
        OUT_OF_STOCK,
        TOO_SLOW,
        NO_RIDER,
        OTHER
    }

    /**
     * 询价结果。
     *
     * @param available 渠道可用；为 false 时稍后再询，不代表没有运力
     * @param unavailable 报不出价的运力与原因（OUT_OF_RANGE、OVERWEIGHT、NO_COURIER、NOT_ENABLED……）
     */
    record Quotes(boolean available, List<Quote> quotes, List<Unavailable> unavailable) {
        public Quotes {
            quotes = List.copyOf(quotes);
            unavailable = List.copyOf(unavailable);
        }
    }

    record Quote(String courier, Money price, Integer distanceMeters, String quoteRef) {}

    record Unavailable(String courier, String reason) {}

    /**
     * 叫骑手的结果。
     *
     * @param provider 服务商
     * @param providerOrderNo 服务商单号（受理时）
     * @param reason 拒绝原因码（INSUFFICIENT_BALANCE、NOT_ENABLED、STORE_NOT_APPROVED、OUT_OF_RANGE、OVERWEIGHT、NO_COURIER、OTHER；
     *     命令或参数不合格为 REQUEST_INVALID）
     * @param detail 给运营看的说明，不含收件人信息
     */
    record Dispatched(Result result, String provider, String providerOrderNo, String reason, String detail) {

        public enum Result {
            /** 已受理，开始找骑手。 */
            ACCEPTED,
            /** 明确没叫成：按原因换运力、充值或改信息后用新单号重叫。 */
            REJECTED,
            /** 请求没有生效（连接没建立、限流、鉴权失败）：稍后用原单号重试。 */
            RETRY,
            /** 结果未知：可能已经叫到骑手，不能重叫。 */
            UNKNOWN,
            /** 没有绑定即时配送服务商或包被停用。 */
            UNSUPPORTED
        }
    }

    /**
     * 取消（或试算）的结果。
     *
     * @param penalty 违约金；没有为 0 元，服务商没给为空
     * @param reason 不能取消的原因（TOO_LATE 已取货、NOT_FOUND、OTHER）
     */
    record Cancelled(Result result, Money penalty, String reason) {

        public enum Result {
            /** 已取消；试算时表示现在可以取消。 */
            CANCELLED,
            REFUSED,
            /** 渠道暂不可用或结果未知：先查单再决定。 */
            UNKNOWN,
            UNSUPPORTED
        }
    }

    /** @param delivery {@link Found#FOUND} 时非空 */
    record Lookup(Found found, Delivery delivery) {

        public enum Found {
            FOUND,
            NOT_FOUND,
            /** 渠道暂不可用，稍后再查。 */
            RETRY,
            UNSUPPORTED
        }
    }

    /**
     * 配送单的当前情况。
     *
     * @param status PENDING / ACCEPTED / ARRIVED / DELIVERING / DELIVERED / RETURNED / CANCELLED / FAILED
     */
    record Delivery(
            String providerOrderNo,
            String status,
            String courier,
            Rider rider,
            Money cost,
            Money penalty,
            String reason) {}

    record Rider(String name, String phone, BigDecimal longitude, BigDecimal latitude) {
        @Override
        public String toString() {
            return "Rider[***]";
        }
    }
}
