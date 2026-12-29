package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 门店自提（变更 cn-#144，设计 24 页 §5）。交易不依赖商家模块，“哪些门店可自提、从哪个发货点出、预计何时备好”由这里给出，结算展示与提交用同一份结果。
 */
public interface PickupApi {

    /**
     * 卖家现在可自提的门店：总开关打开、中国站、门店启用并开通自提、设了营业时间与发货点。没有时为空列表。
     *
     * @param paidAt 预计付款时刻，从它起累计备货时长
     */
    List<PickupStore> stores(long sellerId, Instant paidAt);

    /** 这些子单的自提情况（没有自提单的不返回）；交易、售后判断买家能不能取消、是否已按逾期未取结案，用同一份。 */
    Map<String, OrderPickup> orders(Collection<String> orderNos);

    /** 过了截单时刻，门店已向供货商订货。 */
    String LOCK_CUTOFF = "CUTOFF";

    /** 已备好但过了最晚取货时间：逾期未取不退款。 */
    String LOCK_OVERDUE = "OVERDUE";

    /**
     * @param cancelLock 买家现在不能自己取消的原因 {@link #LOCK_CUTOFF} / {@link #LOCK_OVERDUE}；可以取消为 null。店员与客服取消不受它限制
     * @param cancelUntil 买家可以自己取消到什么时候；不限为 null
     * @param uncollected 已按“逾期未取”结案：货没有交给买家，也不退款
     */
    record OrderPickup(String orderNo, String cancelLock, Instant cancelUntil, boolean uncollected) {}

    /**
     * @param line1 街道地址；state / city / district / regionCode 同收货地址快照的口径
     * @param businessHours 营业时间：MONDAY … SUNDAY → ["09:00-18:00"]，没有的为休息
     * @param staffedHours 店员在店时间，同上
     * @param closedDates 临时停业日期 yyyy-MM-dd
     * @param warehouseId 关联的发货点，自提只在这里分配库存
     * @param cancelUntil 现在付款的话，买家可以自己取消到什么时候（截单）；不限为 null
     * @param readyAt 预计备好时间（只累计营业时间）
     * @param selfService 门店允许买家自助取件
     * @param selfMaxAmount 自助取件的订单实付上限
     * @param note 取货说明
     * @param place 地图位置与照片
     */
    record PickupStore(
            long storeId,
            String name,
            String line1,
            String city,
            String state,
            String district,
            String regionCode,
            String zip,
            String phone,
            Map<String, List<String>> businessHours,
            Map<String, List<String>> staffedHours,
            List<String> closedDates,
            long warehouseId,
            Instant readyAt,
            boolean selfService,
            Money selfMaxAmount,
            String note,
            Instant cancelUntil,
            PickupPlace place) {}

    /**
     * 门店在哪（变更 cn-#151）。
     *
     * @param longitude 经度（gcj02），十进制字符串；没设坐标为 null
     * @param latitude 纬度（gcj02）
     * @param photos 门店照片地址，第一张是门头照；没有为空
     */
    record PickupPlace(String longitude, String latitude, List<String> photos) {}
}
