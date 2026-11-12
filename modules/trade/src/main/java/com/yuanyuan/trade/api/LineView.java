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
 * @param refundedQuantity 已退件数（order_item.refunded_quantity：退货退款、仅退款、拦截取消都计入；变更 iteration-5 #742）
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
        ServiceStatusView service,
        Quantity refundedQuantity) {

    /** 追加 refundedQuantity 前的构造器（已退件数按 0）。 */
    public LineView(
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
        this(
                itemId,
                itemType,
                parentItemId,
                offerId,
                productId,
                title,
                image,
                saleAttrs,
                unitPrice,
                quantity,
                itemAmount,
                discount,
                payAmount,
                aftersaleStatus,
                extAttrs,
                service,
                Quantity.ZERO);
    }

    /** 来自履约服务工单。 */
    public record ServiceStatusView(String workOrderNo, String status, String appointmentText) {}
}
