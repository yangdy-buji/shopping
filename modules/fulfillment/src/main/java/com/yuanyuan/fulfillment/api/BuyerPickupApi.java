package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 买家侧的门店自提（变更 cn-#144，设计 24 页 §5.4.1、§5.9）：订单页的自提信息、取货码、扫包裹标签自助取件。 */
public interface BuyerPickupApi {

    /** 子单的自提信息；还没付款或自提单还没建好时 status 为 null，只有门店资料。门店已删除时门店字段为空。 */
    PickupInfo info(long buyerId, String orderNo, long storeId);

    /** 取货码：只在待取货且没有退款、售后、争议在处理时返回，否则 FUL_PICKUP_NOT_ALLOWED 等。 */
    PickupCode code(long buyerId, String orderNo);

    /** 扫包裹标签后查看：标签无效或不是本人的包裹 FUL_PICKUP_LABEL_INVALID / FUL_PICKUP_NOT_YOURS，不带任何订单信息。不出库。 */
    ScannedPickup scan(long buyerId, String labelToken);

    /**
     * 确认取走：门店开着自助、营业中、金额不超过上限，且通过与店员交货相同的检查；重复确认返回同一结果。
     *
     * @param device 客户端与浏览器标识，记入交货记录
     */
    ScannedPickup confirm(long buyerId, String labelToken, String device);

    /**
     * @param status PENDING_PICKUP_PREP / READY_FOR_PICKUP / DELIVERED / INTERCEPTED / CANCELLED；没有自提单为 null
     * @param pickupNo 取货号，如 A-012；备好前为 null
     * @param refunding 已要求退款，或申请取消后等店员确认
     * @param cancelWaitingForStore 已申请取消，等店员确认包裹还在后退款
     * @param selfService 这一单可以自助扫码取件（门店开着自助且金额不超过上限）
     * @param due 实际偏重、到店须补的差价（在店里付，不经过平台）；没有或已取走为 null
     * @param cancelNeedsStoreCheck 现在申请取消要等店员确认包裹还在才退款（门店开着自助且已备好，与金额无关）；取消前的提问据此写
     * @param closedUncollectedAt 逾期未取、门店已结案的时间（不退款，pickedUpAt 为 null）；没有为 null
     * @param cancelUntil 买家可以自己取消到什么时候（门店截单）；不限为 null。能不能取消以订单动作为准
     * @param businessHours MONDAY … SUNDAY → ["09:00-18:00"]
     * @param place 门店的地图位置与照片；门店已删除为 null
     */
    record PickupInfo(
            String status,
            String pickupNo,
            Integer packageCount,
            Instant expectedReadyAt,
            Instant readyAt,
            Instant holdUntil,
            Instant pickedUpAt,
            boolean refunding,
            boolean cancelWaitingForStore,
            boolean selfService,
            String storeName,
            String storeAddress,
            String storePhone,
            Map<String, List<String>> businessHours,
            Map<String, List<String>> staffedHours,
            List<String> closedDates,
            String note,
            boolean cancelNeedsStoreCheck,
            Money due,
            Instant closedUncollectedAt,
            Instant cancelUntil,
            PickupApi.PickupPlace place) {}

    /**
     * @param token 动态码，展示为二维码
     * @param code 8 位数字码，同时要报取货人手机号后 4 位
     */
    record PickupCode(String pickupNo, String token, Instant expiresAt, String code, int refreshAfterSeconds) {}

    record ScannedItem(String title, Quantity quantity) {}

    /**
     * @param pickedUpAt 已取走的时间；未取走为 null
     * @param block 现在不能自助取走的原因：SELF_OFF / STORE_CLOSED / OVER_LIMIT / EXPIRED / REFUNDING / HOLD / NOT_READY；可以取走为 null
     */
    record ScannedPickup(
            String orderNo,
            String pickupNo,
            int packageCount,
            List<ScannedItem> items,
            Money payAmount,
            Instant pickedUpAt,
            String block,
            String storeName,
            String storePhone,
            Map<String, List<String>> staffedHours,
            Map<String, List<String>> businessHours) {}
}
