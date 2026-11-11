package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.ItemType;
import java.util.List;
import java.util.Map;

/**
 * 订单行视图（订单卡片、详情；买家与商家共用）。金额为下单冻结值，discount 为正数的优惠合计。
 *
 * @param itemAmount 单价 × 数量（优惠与税前）；列表行展示它，各行相加等于价格明细的 Items（变更 iteration-5 #698）
 * @param itemType GOODS / GIFT / SERVICE（复用 shop-pricing-core 的 ItemType，变更 #10）
 * @param parentItemId GIFT、SERVICE 行指向主商品行
 * @param extAttrs 下单快照，仅 buyer_visible（如 plat.packing_slip，变更 iteration-5 #432）
 * @param service 仅 SERVICE 行（服务类商品随迭代 6），否则为空
 */
public record LineView(
        long itemId,
        ItemType itemType,
        Long parentItemId,
        long offerId,
        long productId,
        String title,
        String image,
        List<SaleAttr> saleAttrs,
        Money unitPrice,
        Quantity quantity,
        Money itemAmount,
        Money discount,
        Money payAmount,
        AftersaleSummary aftersaleStatus,
        Map<String, String> extAttrs,
        ServiceStatusView service) {

    /** 来自履约服务工单。 */
    public record ServiceStatusView(String workOrderNo, String status, String appointmentText) {}
}
