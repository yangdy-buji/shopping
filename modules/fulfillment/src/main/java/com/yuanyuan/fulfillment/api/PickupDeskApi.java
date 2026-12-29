package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.util.List;

/**
 * 门店自提的门店侧操作（变更 cn-#144，设计 24 页 §5.4、§5.5）：备货、交货、延长与到期确认。deliveryNo 不存在或不属于该卖家抛 FUL_PICKUP_NOT_FOUND；
 * 当前不允许的操作抛 FUL_PICKUP_NOT_ALLOWED，变体给出原因；有售后、争议或待复核的抛 FUL_AFTERSALE_HOLD / FUL_DISPUTE_HOLD / FUL_RISK_HOLD。
 */
public interface PickupDeskApi {

    PageResult<PickupRow> list(PickupQuery query);

    /**
     * 已备好：占用取货号、生成取货码与标签令牌、起算保留期并发 PickupReady。不动库存（付款时已扣）。
     *
     * @param due 实际偏重、买家到店须补的差价（扫店内收款码，不经过平台）；没有为 null。不超过 fulfillment.pickup.due-max-amount。
     *     有差价的不能自助取走，店员交货时须确认已收
     */
    PickupLabel markReady(DeskCommand cmd, int packageCount, Money due);

    /** 无法备货：整单退款；unsellableItemIds 为缺少或损坏的行，退款时不回可售库存。备货中与待取货都可以。 */
    void cannotPrepare(DeskCommand cmd, List<Long> unsellableItemIds, String reason);

    /** 按买家出示的动态码，或 8 位取货码加取货人手机后 4 位查单；storeId 不符时照常返回并在 block 里写明。 */
    PickupRow lookup(PickupLookup query);

    /** 交货：出库并记签收，与买家取消、到期退款只有一个成功。 */
    void handOver(HandOver cmd);

    /** 补记交货：货已被拿走但没有扫码；过了最晚取货时间也可以记，reason 必填。有等确认的取消时，取消随之不成立、不退款。 */
    void recordHandedOver(DeskCommand cmd, String reason);

    /**
     * 逾期未取结案（用户 2026-12-28 同意，变更 cn-#149）：过了最晚取货时间买家仍没来，不退款，货由门店处理、不回可售库存；reason 必填。
     * 没过期、有售后或申请取消在处理时不能用。包裹其实已被拿走的用 {@link #recordHandedOver}。
     */
    void closeUncollected(DeskCommand cmd, String reason);

    /** 延长保留 days 个营业日，累计不超过 fulfillment.pickup.extend-max-days；返回新的最晚取货时间。 */
    Instant extend(DeskCommand cmd, int days);

    /** 补打标签：换新令牌，旧标签失效；取货号不变。 */
    PickupLabel reissueLabel(DeskCommand cmd);

    /** 买家已申请取消或退款，店员确认包裹还在货架上：按申请拦下并退款。逾期未取的不退款。 */
    void confirmOnShelf(DeskCommand cmd);

    /** 取货人的完整手机号，供店员打电话（逾期催领、无法备货）；只有备货中和待取货的单能查，其他状态抛 closed。调用方须记审计。 */
    PickupContact contact(long sellerId, String deliveryNo);

    record PickupContact(String name, String phone) {
        @Override
        public String toString() {
            return "PickupContact[***]";
        }
    }

    /** @param operatorId 店员账号 */
    record DeskCommand(long sellerId, String deliveryNo, long operatorId) {}

    /**
     * @param method STAFF_CODE（店员核对取货码）/ SELF_SCAN（买家自助扫码，operatorId 为买家账号）
     * @param storeId 交货门店，须与自提单一致
     * @param dueCollected 店员确认已收差价；有差价而没确认的不能交货
     */
    record HandOver(
            long sellerId,
            String deliveryNo,
            long storeId,
            String method,
            long operatorId,
            String note,
            boolean dueCollected) {
        public HandOver(long sellerId, String deliveryNo, long storeId, String method, long operatorId, String note) {
            this(sellerId, deliveryNo, storeId, method, operatorId, note, false);
        }
    }

    /**
     * @param tab PREPARING / READY / TO_CONFIRM（待处理：逾期未取要催领，或申请取消待店员确认包裹还在）/ DONE / ALL
     * @param keyword 订单号或取货号，可空
     */
    record PickupQuery(long sellerId, Long storeId, String tab, String keyword, PageQuery page) {}

    record PickupLookup(long sellerId, long storeId, String token, String code, String phoneLast4) {
        @Override
        public String toString() {
            return "PickupLookup[storeId=" + storeId + "]";
        }
    }

    /**
     * @param token 标签二维码的令牌，只在这里返回一次，库里只存哈希
     * @param selfService 买家可以扫标签自助取件（备好时门店开着自助、没有要补的差价）；标签据此印“用微信扫一扫”
     */
    record PickupLabel(
            String deliveryNo,
            String pickupNo,
            String token,
            int packageCount,
            Instant holdUntil,
            boolean selfService) {
        @Override
        public String toString() {
            return "PickupLabel[deliveryNo=" + deliveryNo + "]";
        }
    }

    record PickupItem(long itemId, String title, Quantity quantity) {}

    /**
     * @param contactName 取货人姓名
     * @param phoneMasked 掩码后的取货人手机号
     * @param block 现在不能交货的原因（NOT_READY / WRONG_STORE / EXPIRED / REFUNDING / CANCEL_REQUESTED / HOLD / CLOSED），可以交货为空
     * @param handedMethod STAFF_CODE / SELF_SCAN / STAFF_RECORDED / UNCOLLECTED（逾期未取结案，没有交给买家）
     * @param cancelRequestedAt 买家已申请取消或退款，等店员确认包裹还在；没有为空
     */
    record PickupRow(
            String deliveryNo,
            String orderNo,
            long storeId,
            String storeName,
            String pickupNo,
            DeliveryStatus status,
            int packageCount,
            List<PickupItem> items,
            Money payAmount,
            String contactName,
            String phoneMasked,
            Instant expectedReadyAt,
            Instant readyAt,
            Instant holdUntil,
            boolean toConfirm,
            String refundReason,
            String block,
            Instant handedOverAt,
            String handedMethod,
            Long handedBy,
            String handedNote,
            Instant cancelRequestedAt,
            boolean overdue,
            Money due) {
        @Override
        public String toString() {
            return "PickupRow[deliveryNo=" + deliveryNo + ", status=" + status + "]";
        }
    }
}
