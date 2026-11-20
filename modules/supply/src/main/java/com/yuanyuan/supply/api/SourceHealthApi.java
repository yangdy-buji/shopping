package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;

/**
 * 货源健康的只读统计（平台 SPI 计划 X4，待定 X4-1：只读追加；设计变更 platform-spi #661）。调用方：selection（上架后复盘的缺货、成本变化、
 * 索赔与采购实付；综合分供应维 v2 的供应商历史缺货率与纠纷率）。只读本模块的表，不调接入包。区间为 UTC [from, to)，最长 92 天。
 */
public interface SourceHealthApi {

    int MAX_IDS = 200;

    int MAX_DAYS = 92;

    /** 按 offer（经绑定）汇总；没有绑定的 offer 不在结果里。超过上限或区间不合法抛 {@code SUP_INVALID_ARGUMENT}。 */
    Map<Long, OfferSourceHealth> byOffer(Collection<Long> offerIds, Instant from, Instant to);

    /** 按供应商汇总区间内的采购单、缺货拒单与索赔（区间内没有采购单的供应商也返回，计数为 0）。 */
    Map<Long, SupplierHistory> bySupplier(Collection<Long> supplierIds, Instant from, Instant to);

    /**
     * @param available 当前可售数（启用中的绑定：各变体各仓合计 ÷ pack_qty 向下取整，再求和；供应商没报过库存为 0）
     * @param stockKnown 至少一个绑定变体有库存数据
     * @param purchaseOrders 区间内建单、已被供应商受理的采购单数（含该 offer 的行）
     * @param stockouts 区间内含该 offer、被供应商以缺货（OUT_OF_STOCK）拒单的采购单数
     * @param claims 区间内建的、关联到含该 offer 的采购单的索赔数
     * @param purchasePaid 采购实付：已受理采购单里该 offer 的行成本（实际单价优先，否则预期单价）× 货源件数，加按行成本比例分摊的采购单其余应付
     *     （实付总额高出行成本合计的部分，如 CJ 的运费，#368）
     * @param purchaseUnits 上述行的平台件数
     * @param costChangeRatio 首选绑定（priority 最小）变体在区间内的成本变化（最后一次新价 − 区间内第一次旧价）÷ 旧价，四位小数；区间内没有变化为空
     */
    record OfferSourceHealth(
            long available,
            boolean stockKnown,
            long purchaseOrders,
            long stockouts,
            long claims,
            Money purchasePaid,
            long purchaseUnits,
            BigDecimal costChangeRatio) {}

    /**
     * @param purchaseOrders 区间内建单且已提交给供应商的采购单数
     * @param stockouts 其中被供应商以缺货拒单的
     * @param claims 区间内建的索赔数
     */
    record SupplierHistory(long purchaseOrders, long stockouts, long claims) {}
}
