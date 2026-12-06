package com.yuanyuan.channel.tax.application;

import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest;
import com.yuanyuan.common.Money;
import java.util.List;

/**
 * 平台内部的税务引擎接口（平台 SPI 计划 M4）：{@link TaxProviderService} 只认它，不认具体渠道。方法与契约 {@code TaxEngineProvider} 的端口对应
 * （计算 ↔ {@code calculations().calculate}，提交 ↔ {@code transactions().createFromCalculation}，冲回 ↔ {@code transactions().reverse}），
 * 模型沿用平台 DTO。失败统一抛 {@link TaxEngineException}。
 *
 * <p>实现：{@link SpiTaxEngine}（经运行时调用接入包，配置了引擎密钥才装配）与 {@link FallbackTaxEngineProvider}（备用税率表，平台默认实现，只能计算）。
 */
public interface TaxEngine {

    /** 计算一个分组（一个发货地）。结果 {@code estimated = false}、州规定费用为空（费用由平台按规则表算）。 */
    GroupTax calculate(TaxRequest request, TaxGroup group);

    /** 把计算提交为税务交易；幂等键 {@code commit-<calculationId>}。 */
    Transaction createTransaction(String calculationId, String reference);

    /**
     * 冲回：full 冲回整笔（含零售配送费）；partial 按行与运费冲回。幂等键 {@code reverse-<reference>-<originalTransaction>}（换交易即换键）。
     *
     * @return 冲回交易 id
     */
    String createReversal(
            String originalTransaction,
            String reference,
            boolean full,
            List<ReversalLine> lines,
            Money shippingAmount,
            Money shippingTax);

    /** 一次已提交的税务交易：冲回时按 reference 找 original_line_item。 */
    record Transaction(String id, List<TransactionLine> lines, Money shippingAmount, Money shippingTax) {}

    /** amount / amountTax 为正数（交易）。 */
    record TransactionLine(String reference, String lineItemId, Money amount, Money amountTax) {}

    /** 冲回行：金额为正数。 */
    record ReversalLine(String originalLineItem, String reference, Money amount, Money amountTax) {}
}
