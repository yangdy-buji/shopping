package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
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

    /**
     * @param line1 街道地址；state / city / district / regionCode 同收货地址快照的口径
     * @param businessHours 营业时间：MONDAY … SUNDAY → ["09:00-18:00"]，没有的为休息
     * @param staffedHours 店员在店时间，同上
     * @param closedDates 临时停业日期 yyyy-MM-dd
     * @param warehouseId 关联的发货点，自提只在这里分配库存
     * @param readyAt 预计备好时间（只累计营业时间）
     * @param selfService 门店允许买家自助取件
     * @param selfMaxAmount 自助取件的订单实付上限
     * @param note 取货说明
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
            String note) {}
}
