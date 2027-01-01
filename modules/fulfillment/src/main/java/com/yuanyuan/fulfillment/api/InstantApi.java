package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 同城即时配送的结算判定（变更 cn-#170，设计 24 页 §6）：哪些门店能送到买家标的位置、多远、收多少。交易不依赖商家模块，展示与提交用同一份结果。
 */
public interface InstantApi {

    /** 收货地址没有地图位置，算不出距离。 */
    String NO_LOCATION = "NO_LOCATION";

    String OUT_OF_RANGE = "OUT_OF_RANGE";
    /** 门店不在营业，或打烊前来不及备好。 */
    String STORE_CLOSED = "STORE_CLOSED";

    /**
     * 卖家开通了即时配送的门店，能送的在前、再按距离由近到远。没有门店、总开关关闭、没接配送公司或不是中国站时为空列表。
     *
     * @param longitude 收货位置（gcj02），没有时为空
     * @param paidAt 预计付款时刻
     */
    List<InstantStore> stores(long sellerId, BigDecimal longitude, BigDecimal latitude, Instant paidAt);

    /** 一单的重量上限（公斤）。 */
    BigDecimal maxWeightKg();

    /**
     * @param warehouseId 关联的发货点，即时配送只在这里分配库存
     * @param reason 现在不能送的原因（本接口的常量），能送为空
     * @param distanceMeters 门店到收货位置的直线距离；没有收货位置为空
     * @param fee 这个距离的配送费；超出范围或没有收货位置为空
     * @param minAmount 起送价（商品金额），不限为空
     * @param readyAt 现在付款的话预计备好、可以叫骑手的时间；门店不在营业时为空
     */
    record InstantStore(
            long storeId,
            String name,
            long warehouseId,
            String reason,
            Integer distanceMeters,
            Money fee,
            Money minAmount,
            Instant readyAt) {}
}
