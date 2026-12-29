package com.yuanyuan.spi.payment;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 发货信息上传请求（契约 1.2，cn-#36）。按「商户号 + 商户订单号」定位微信支付订单（商户订单号 = 渠道支付号 = 平台 txnNo）。
 *
 * @param channelPaymentId 渠道支付号（微信支付 out_trade_no）
 * @param payerOpenId 付款人 openid（个人标识，不进日志）
 * @param logisticsType 物流方式
 * @param allDelivered 分拆发货（多于一个包裹）时是否已全部发出
 * @param packages 包裹，1–15 个，合单支付时每笔子单 1–15 个；快递时运单号与快递公司编码必填
 * @param uploadTime 上传时间，须晚于该订单上一次上传
 */
public record ShippingInfoRequest(
        String channelPaymentId,
        String payerOpenId,
        LogisticsType logisticsType,
        boolean allDelivered,
        List<ShippingPackage> packages,
        Instant uploadTime) {

    public ShippingInfoRequest {
        Objects.requireNonNull(channelPaymentId, "channelPaymentId");
        Objects.requireNonNull(logisticsType, "logisticsType");
        Objects.requireNonNull(uploadTime, "uploadTime");
        packages = packages == null ? List.of() : List.copyOf(packages);
    }

    /** 物流方式（微信 logistics_type 1–4）。 */
    public enum LogisticsType {
        /** 快递。 */
        EXPRESS(1),
        /** 同城配送。 */
        SAME_CITY(2),
        /** 虚拟商品（含服务）。 */
        VIRTUAL(3),
        /** 用户自提。 */
        PICKUP(4);

        private final int code;

        LogisticsType(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }
    }

    /**
     * @param trackingNo 运单号
     * @param carrierCode 平台快递公司编码（承运商字典 carrier_code，如 SF、YD）；渠道侧编码由接入包按连接参数映射，映射不到时不发送
     * @param itemDesc 商品描述，最多 120 字
     * @param receiverContact 收件人联系方式，已掩码（如 +86-138****1234）；顺丰必填
     * @param splitNo 合单支付时包裹属于哪一笔子单（契约 1.5），其他为空
     */
    public record ShippingPackage(
            String trackingNo, String carrierCode, String itemDesc, String receiverContact, String splitNo) {

        /** 契约 1.2 的形状：不是合单支付。 */
        public ShippingPackage(String trackingNo, String carrierCode, String itemDesc, String receiverContact) {
            this(trackingNo, carrierCode, itemDesc, receiverContact, "");
        }

        public ShippingPackage {
            splitNo = splitNo == null ? "" : splitNo;
        }
    }

    @Override
    public String toString() {
        return "ShippingInfoRequest[channelPaymentId=" + channelPaymentId + ", logisticsType=" + logisticsType
                + ", allDelivered=" + allDelivered + ", packages=" + packages.size() + ", uploadTime=" + uploadTime
                + "]";
    }
}
