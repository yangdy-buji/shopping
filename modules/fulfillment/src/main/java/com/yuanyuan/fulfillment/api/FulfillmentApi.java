package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * 履约内部接口（履约“服务接口（Java）”FulfillmentApi）：一期进程内调用。迭代 2 只提供交易计价与结算页需要的纯计算：
 * calculateFreight（计价 ORDER_PROMOTION / FREIGHT 步骤）与 estimateDelivery（结算页预计送达）。
 * fulfill、updateReceiver、售后协作、订阅钩子等随迭代 3 加入；上门服务 ServiceAppointmentApi（holdSlot / releaseSlot）随服务类商品（迭代 6）加入。
 */
public interface FulfillmentApi {

    /**
     * 基础运费（纯计算，无副作用）：交易按“卖家 + 配送方 + 配送方式”各组一个 FreightQuery 一次批量调用，运费由交易按重量分摊到各拆单分组
     * （多仓拆单不重复收费）。不在配送范围时 deliverable = false。按 queryKey 回填结果，顺序与入参一致。
     */
    List<FreightQuote> calculateFreight(List<FreightQuery> queries);

    /** 预计送达：入参为库存 previewSourcing / sourceAndLock 返回的仓库（截单时间、备货天数、时区），多仓取最晚。 */
    DeliveryEstimate estimateDelivery(EstimateDeliveryQuery query);

    /**
     * @param offerId 运费模板按 offer 指定（offer.freight_template_id），为空用卖家默认模板
     * @param weightOz 由产品 weight_lb × 16 换算；调用方也可只传 weightLb，换算在履约入口完成
     */
    record FreightLine(
            long offerId, Quantity quantity, BigDecimal weightOz, BigDecimal weightLb, Long freightTemplateId) {}

    /**
     * @param queryKey 调用方的组键（如 sellerId:deliveryBy:serviceLevel），结果按它回填（设计只有 sellerId，同一卖家多组时无法对应，变更 #15）
     * @param deliveryBy PLATFORM（平台配送运费模板）/ SELLER（商家运费模板）
     * @param serviceLevel STANDARD / EXPEDITED
     */
    record FreightQuery(
            String queryKey,
            long sellerId,
            String deliveryBy,
            String shipToState,
            String shipToZip,
            String serviceLevel,
            List<FreightLine> lines) {}

    /** @param undeliverableReason 面向买家的英文提示（如 "This item can't be shipped to AK"） */
    record FreightQuote(
            String queryKey, long sellerId, boolean deliverable, Money freight, String undeliverableReason) {}

    record EstimateWarehouse(
            long warehouseId, String originZip, String timezone, LocalTime cutoffTime, int handlingDays) {}

    record EstimateDeliveryQuery(
            List<EstimateWarehouse> warehouses, String shipToZip, String serviceLevel, Instant orderTime) {}

    /** 日期按收货地业务日；beforeCutoff 表示今天还赶得上截单。 */
    record DeliveryEstimate(LocalDate shipBy, LocalDate earliest, LocalDate latest, boolean beforeCutoff) {}
}
