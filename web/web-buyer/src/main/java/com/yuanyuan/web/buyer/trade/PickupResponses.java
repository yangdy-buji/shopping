package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.fulfillment.api.BuyerPickupApi;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 门店自提的买家响应（变更 cn-#144）。 */
final class PickupResponses {

    private PickupResponses() {}

    /**
     * @param status PENDING_PICKUP_PREP（备货中）/ READY_FOR_PICKUP（可取货）/ DELIVERED（已取走）/ INTERCEPTED、CANCELLED（已取消）；还没付款或刚付款为 null
     * @param pickupNo 取货号；备好前为 null
     * @param holdUntil 最晚取货时间；备好前为 null
     * @param refunding 已要求退款或取消，不能再取货
     * @param cancelWaitingForStore 已申请取消，门店确认包裹还在后退款
     * @param selfService 可以到店自己扫包裹标签取走；false 时由店员交货
     * @param dueAmount 实际偏重、到店须补的差价（元，在店里付，不经过平台）；没有或已取走为 null。有差价的不能自助取走
     * @param cancelNeedsStoreCheck 现在申请取消要等店员确认包裹还在才退款（门店开着自助且已备好，与金额无关）；取消前的提问据此写
     * @param closedUncollectedAt 逾期未取、门店已结案的时间：没有取走也不退款，此时 pickedUpAt 为 null；没有为 null
     * @param cancelUntil 买家可以自己取消到什么时候（门店截单）；不限为 null。按钮能不能点仍以 actions 的 CANCEL_AFTER_PAY 为准
     * @param businessHours MONDAY … SUNDAY → ["09:00-18:00"]，没有的日子不营业
     * @param staffedHours 店员在店时间，结构同上
     * @param storePlace 门店的地图位置与照片；没有门店资料为 null
     */
    record PickupInfoResponse(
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
            String dueAmount,
            Instant closedUncollectedAt,
            Instant cancelUntil,
            PickupPlaceResponse storePlace) {
        static PickupInfoResponse of(BuyerPickupApi.PickupInfo p) {
            return new PickupInfoResponse(
                    p.status(),
                    p.pickupNo(),
                    p.packageCount(),
                    p.expectedReadyAt(),
                    p.readyAt(),
                    p.holdUntil(),
                    p.pickedUpAt(),
                    p.refunding(),
                    p.cancelWaitingForStore(),
                    p.selfService(),
                    p.storeName(),
                    p.storeAddress(),
                    p.storePhone(),
                    p.businessHours(),
                    p.staffedHours(),
                    p.closedDates(),
                    p.note(),
                    p.cancelNeedsStoreCheck(),
                    p.due() == null ? null : p.due().amount().toPlainString(),
                    p.closedUncollectedAt(),
                    p.cancelUntil(),
                    PickupPlaceResponse.of(p.place()));
        }
    }

    /**
     * @param longitude 经度（gcj02，高德、腾讯、微信地图通用），十进制字符串；没设坐标为 null，与 latitude 一起
     * @param latitude 纬度（gcj02）
     * @param photos 门店照片地址，第一张是门头照；没有为空数组
     */
    record PickupPlaceResponse(String longitude, String latitude, List<String> photos) {
        static PickupPlaceResponse of(com.yuanyuan.fulfillment.api.PickupApi.PickupPlace p) {
            return p == null ? null : new PickupPlaceResponse(p.longitude(), p.latitude(), p.photos());
        }
    }

    /** @param token 二维码内容，约 90 秒有效 */
    record PickupCodeResponse(String pickupNo, String token, Instant expiresAt, String code, int refreshAfterSeconds) {
        static PickupCodeResponse of(BuyerPickupApi.PickupCode c) {
            return new PickupCodeResponse(c.pickupNo(), c.token(), c.expiresAt(), c.code(), c.refreshAfterSeconds());
        }

        @Override
        public String toString() {
            return "PickupCodeResponse[pickupNo=" + pickupNo + ", token=***, code=***]";
        }
    }

    record ScannedItemResponse(String title, String quantity) {}

    /**
     * @param pickedUpAt 已取走的时间；未取走为 null
     * @param block 现在不能自助取走的原因：SELF_OFF / STORE_CLOSED / PRICE_DUE（有差价要先补）/ OVER_LIMIT / EXPIRED / REFUNDING / HOLD / NOT_READY；可以取走为 null
     */
    record ScannedPickupResponse(
            String orderNo,
            String pickupNo,
            int packageCount,
            List<ScannedItemResponse> items,
            OrderResponses.TradeMoney payAmount,
            Instant pickedUpAt,
            String block,
            String storeName,
            String storePhone,
            Map<String, List<String>> staffedHours,
            Map<String, List<String>> businessHours) {
        static ScannedPickupResponse of(BuyerPickupApi.ScannedPickup p) {
            return new ScannedPickupResponse(
                    p.orderNo(),
                    p.pickupNo(),
                    p.packageCount(),
                    p.items().stream()
                            .map(i -> new ScannedItemResponse(
                                    i.title(), i.quantity().toString()))
                            .toList(),
                    OrderResponses.TradeMoney.of(p.payAmount()),
                    p.pickedUpAt(),
                    p.block(),
                    p.storeName(),
                    p.storePhone(),
                    p.staffedHours(),
                    p.businessHours());
        }
    }
}
