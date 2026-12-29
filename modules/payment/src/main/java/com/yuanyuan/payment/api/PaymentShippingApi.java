package com.yuanyuan.payment.api;

import java.time.Instant;
import java.util.List;

/**
 * 小程序发货信息上传（中国站 C3-3d，变更 cn-#36）。微信小程序要求小程序内微信支付（JSAPI）的订单发货后上传快递公司与运单号，否则资金结算受影响。
 *
 * <p>交易在父单全部实物子单发货后（纯虚拟父单为全部虚拟子单发券 / 发放后，按 VIRTUAL，cn-#67）登记一次（{@link #requestShippingUpload}），支付找到该父单已成功的小程序微信支付尝试、落一行记录并在事务提交后上传，
 * 失败按退避由定时任务重试；网页扫码（Native）、其他支付方式不登记。运营在后台看失败行并重试。
 */
public interface PaymentShippingApi {

    /** 登记上传（幂等：同一支付尝试只登记一次，之后的登记返回 ALREADY_REQUESTED）。不向外抛渠道错误。 */
    RequestOutcome requestShippingUpload(ShippingUploadRequest request);

    /** 后台：按状态列出（status 为空列全部），新的在前。 */
    List<ShippingUploadView> listShippingUploads(String status, int limit);

    /** 后台：失败行重新上传（改回 PENDING、立即排队）；不是 FAILED 抛 PAY_SHIPPING_UPLOAD_NOT_RETRYABLE。 */
    ShippingUploadView retryShippingUpload(String txnNo, long operatorId);

    enum RequestOutcome {
        /** 已登记，提交后上传。 */
        REQUESTED,
        /** 之前已登记。 */
        ALREADY_REQUESTED,
        /** 父单不是小程序内微信支付（或未支付成功），不需要上传。 */
        NOT_APPLICABLE
    }

    /**
     * @param logisticsType EXPRESS / SAME_CITY / VIRTUAL / PICKUP
     * @param packages 1–15 个包裹（多于 15 个由调用方截断），合单支付时每个子单 1–15 个
     */
    record ShippingUploadRequest(String parentOrderNo, String logisticsType, List<ShippingPackage> packages) {
        public ShippingUploadRequest {
            packages = packages == null ? List.of() : List.copyOf(packages);
        }
    }

    /**
     * @param carrierCode 平台快递公司编码（承运商字典 carrier_code）；渠道编码由接入包按连接参数映射
     * @param itemDesc 商品描述（≤ 120 字）
     * @param receiverContact 已掩码的收件人手机号（如 +86-138****1234），顺丰必填
     * @param orderNo 包裹属于哪个子单；为空表示说明的是整个父单（虚拟商品、自提）。入驻商家的合单支付据此分到各子单（iteration-5 #1072）
     */
    record ShippingPackage(
            String trackingNo, String carrierCode, String itemDesc, String receiverContact, String orderNo) {

        public ShippingPackage(String trackingNo, String carrierCode, String itemDesc, String receiverContact) {
            this(trackingNo, carrierCode, itemDesc, receiverContact, "");
        }
    }

    record ShippingUploadView(
            String txnNo,
            String parentOrderNo,
            String provider,
            String logisticsType,
            int packageCount,
            String status,
            int attempts,
            String lastCode,
            String lastMessage,
            Instant nextRetryAt,
            Instant uploadedAt,
            Instant createdAt) {}
}
