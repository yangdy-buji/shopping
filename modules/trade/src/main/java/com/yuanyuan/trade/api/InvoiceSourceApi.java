package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.ItemType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 开票取数（中国站 C3-4c，变更 cn-#39）：只给 invoice 模块。按子单返回当前（扣除已退后）应开票的行与运费，金额均含税（价内税站点）。
 * 只读；不含收货人等个人信息。
 */
public interface InvoiceSourceApi {

    /**
     * 子单开票数据。
     *
     * @throws com.yuanyuan.common.BizException TRADE_ORDER_NOT_FOUND
     */
    InvoiceSource source(String orderNo);

    /**
     * @param status 子单状态
     * @param completedAt 完成时间；未完成为空
     * @param lines 全部行（含已全退、赠品）；是否开票由调用方按净额判断
     * @param freightNet 运费余额（实付运费 − 已退运费，含运费优惠的抵减）
     * @param freightTaxRate 运费税率（C3-4a 下单时记录）；没有运费或美国站为空
     * @param bizCode 子单的业务身份编码
     * @param sellerId 卖家
     * @param sellerIssues 平台入驻商家的子单：销售方是商家，由商家开票（iteration-5 #1073）
     */
    record InvoiceSource(
            String orderNo,
            String parentOrderNo,
            long userId,
            OrderStatus status,
            Instant completedAt,
            List<SourceLine> lines,
            Money freightNet,
            BigDecimal freightTaxRate,
            String bizCode,
            long sellerId,
            boolean sellerIssues) {

        public InvoiceSource {
            lines = List.copyOf(lines);
            bizCode = bizCode == null ? "" : bizCode;
        }
    }

    /**
     * @param net 行净额 = 实付 − 已退（含税）
     * @param remainingQuantity 数量 − 已退数量
     * @param taxRate 税率（C3-4a 下单时记录）；美国站为空
     */
    record SourceLine(
            long itemId,
            ItemType itemType,
            String title,
            String taxCode,
            BigDecimal quantity,
            BigDecimal remainingQuantity,
            Money net,
            BigDecimal taxRate) {}
}
