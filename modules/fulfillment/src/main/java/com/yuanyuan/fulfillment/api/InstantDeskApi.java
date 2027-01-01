package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 同城即时配送的门店侧操作（变更 cn-#170，设计 24 页 §6.3）：备好、叫骑手与重叫、无法备货、门店自己送到。叫骑手、撤回都由后台任务向服务商发起
 * （{@code fulfillment.instant-riders}，每 15 秒），这里只登记要做什么。deliveryNo 不存在或不属于该卖家抛 FUL_INSTANT_NOT_FOUND；当前不允许的操作抛
 * FUL_INSTANT_NOT_ALLOWED，变体给出原因；有售后、争议或待复核的抛 FUL_AFTERSALE_HOLD / FUL_DISPUTE_HOLD / FUL_RISK_HOLD。
 */
public interface InstantDeskApi {

    PageResult<InstantRow> list(InstantQuery query);

    /** 已备好：随即叫骑手。叫骑手会向服务商付费。 */
    void markReady(DeskCommand cmd, int packageCount);

    /** 重叫骑手：上一次已结束的换单号再叫；还在等骑手的先撤回，撤回成功后自动再叫（可能有违约金）。结果不明的要先 {@link #confirmNoRider}。 */
    void redial(DeskCommand cmd);

    /** 不叫骑手了（门店自己送）：还没叫到的停止再叫，已叫到的撤回（可能有违约金）；之后可以 {@link #recordDelivered} 或重叫。 */
    void stopRider(DeskCommand cmd);

    /** 叫骑手结果不明，或服务商不肯撤回时，门店向服务商核实确实没有骑手；之后可以重叫或退款。reason 必填。 */
    void confirmNoRider(DeskCommand cmd, String reason);

    /** 无法备货或叫不到骑手：整单退款，已叫的骑手先撤回；unsellableItemIds 为缺少或损坏的行，退款时不回可售库存。reason 必填。 */
    void cannotDeliver(DeskCommand cmd, List<Long> unsellableItemIds, String reason);

    /** 门店自己送到了，或骑手已送到但没有收到推送：记发出并签收。没有在路上的骑手时才能用；reason 必填。 */
    void recordDelivered(DeskCommand cmd, String reason);

    /** 收货人姓名、完整手机号与地址，门店自己送或联系买家时用；只有没结束的单能查。调用方须记审计。 */
    InstantContact contact(long sellerId, String deliveryNo);

    /** 向服务商查骑手姓名、电话与位置；没有骑手或查不到为 null。不落库，调用方不得写日志。 */
    RiderView rider(long sellerId, String deliveryNo);

    /** 要店员处理的原因。 */
    enum Attention {
        /** 太久没人接单。 */
        NO_RIDER,
        /** 没叫成（reason 为原因码，如 INSUFFICIENT_BALANCE）。 */
        CALL_FAILED,
        /** 叫骑手的结果不明，要向服务商核实。 */
        CALL_UNKNOWN,
        /** 骑手已撤回，还没重叫。 */
        RIDER_CANCELLED,
        /** 服务商不肯撤回骑手。 */
        RECALL_REFUSED,
        /** 骑手取货后没送到，货已退回门店。 */
        RETURNED,
        /** 骑手取货后配送失败。 */
        FAILED_ON_WAY,
        /** 订单已取消或已重叫，却又有骑手接单：向服务商核实并撤回。 */
        EXTRA_RIDER
    }

    record DeskCommand(long sellerId, String deliveryNo, long operatorId) {}

    /**
     * @param tab PREPARING / WAITING（等骑手）/ DELIVERING / ATTENTION（待处理）/ DONE / ALL
     * @param keyword 订单号，可空
     */
    record InstantQuery(long sellerId, Long storeId, String tab, String keyword, PageQuery page) {}

    record InstantItem(long itemId, String title, Quantity quantity) {}

    /**
     * @param riderStatus 还没叫过骑手为空
     * @param attentionReason 服务商的原因码，没有为空
     * @param cost 本单到现在的实际运费与违约金合计，没有为 0
     * @param cancelling 买家取消在等骑手撤回结果
     */
    record InstantRow(
            String deliveryNo,
            String orderNo,
            long storeId,
            String storeName,
            DeliveryStatus status,
            RiderStatus riderStatus,
            String courier,
            Attention attention,
            String attentionReason,
            Integer distanceMeters,
            int packageCount,
            List<InstantItem> items,
            String contactName,
            String phoneMasked,
            Instant expectedReadyAt,
            Instant readyAt,
            Instant riderCalledAt,
            Money cost,
            boolean cancelling,
            boolean refunding,
            Instant createdAt) {
        @Override
        public String toString() {
            return "InstantRow[deliveryNo=" + deliveryNo + ", status=" + status + "]";
        }
    }

    record InstantContact(String name, String phone, String address) {
        @Override
        public String toString() {
            return "InstantContact[***]";
        }
    }

    record RiderView(String name, String phone, BigDecimal longitude, BigDecimal latitude) {
        @Override
        public String toString() {
            return "RiderView[***]";
        }
    }
}
