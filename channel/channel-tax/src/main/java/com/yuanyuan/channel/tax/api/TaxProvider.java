package com.yuanyuan.channel.tax.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 税务 SPI（交易“计价流水线”TaxProvider；总纲 §3 调用矩阵：交易 → 渠道（税务）quote / commit / reverse）。只被交易调用。
 * 引擎经平台 SPI 运行时调用税务接入包（一期 Stripe Tax，{@code plugins/shop-plugin-tax-stripe}，平台 SPI 计划 M4）；引擎超时（1.5 秒、重试 1 次）、
 * 不可用、熔断打开或包被停用时按州基础税率（sys_config，州 + 邮编前缀；平台默认实现）估算，
 * 返回 estimated = true，不拒单（非功能与安全基线 §4；迭代 2 决定 #2）。
 *
 * <p>与设计的差异（变更 #12、#13）：设计把 SPI 放在交易 infrastructure，按调用矩阵与 ArchUnit 放在本模块；Stripe Tax 一次计算只有一个发货地，
 * 多仓拆单时按分组（子单）各算一次，commit / reverse 按子单进行；州规定费用（REGULATORY_FEE）随税一并返回。
 * 改地址的 adjust 迭代 3 追加（default 方法，实现随切片 4，变更 iteration-3 #23）。
 */
public interface TaxProvider {

    /** 计价：CONFIRM 估算；SUBMIT 返回各分组的 calculationId（记入 TAX 明细 source_id）。无副作用。 */
    TaxQuote quote(TaxRequest request);

    /**
     * 支付成功后把一个分组的计算提交为正式税务交易（供申报）。幂等键 calculationId；reference 为子单号。
     * 失败经事件发布登记重试，不阻塞订单主流程。降级估算的子单由补算任务先重新 quote 再 commit。
     */
    void commit(String calculationId, String orderNo);

    /**
     * 按行冲回已提交的税务交易：每行提交应税金额与税额，运费行 lineRef = SHIPPING:{子单号}。幂等键 refundNo（拒付败诉为拒付号）。
     * 子单尚未提交（提交待重试或降级待补算）抛 CHANNEL_TAX_UNAVAILABLE 由调用方重试；行与已提交交易不符抛 CHANNEL_TAX_REVERSE_INVALID。
     */
    void reverse(String orderNo, String refundNo, List<TaxReverseLine> lines);

    /**
     * 付款后改地址：按新地址重算（newRequest.mode = SUBMIT）并调整该子单已提交的税务交易；幂等键 changeNo。返回新的税额（交易据此算差额退款）。
     * 子单尚未提交时只重算不调整（由 commit 提交新计算）。
     */
    default TaxQuote adjust(String orderNo, String changeNo, TaxRequest newRequest) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /**
     * @param mode CONFIRM / SUBMIT（SUBMIT 时引擎保存计算供 commit；CONFIRM 可走缓存）
     * @param shipTo 收货地址（个人信息，不得写日志）
     */
    record TaxRequest(String mode, String currency, TaxAddress shipTo, List<TaxGroup> groups) {}

    /** 发货地或收货地。toString 不输出街道。 */
    record TaxAddress(String line1, String line2, String city, String state, String zip, String country) {
        @Override
        public String toString() {
            return "TaxAddress[state=" + state + ", country=" + country + "]";
        }
    }

    /**
     * 一个拆单分组（一张子单）的计税输入。
     *
     * @param groupKey 子单落库后 reference 为子单号；计价阶段为分组键
     * @param freightAmount 运费扣除运费优惠后的金额（可为 0）
     */
    record TaxGroup(String groupKey, TaxAddress shipFrom, List<TaxLine> lines, Money freightAmount) {}

    /**
     * @param lineRef 行键（计价阶段）或订单行 id（提交后）
     * @param amount 优惠后的行金额（应税基数）；赠品行传原价并在 discount 中给出 100% 折扣，由引擎按州规则处理
     * @param taxCode 商品税码（服务行用服务税码）
     */
    record TaxLine(String lineRef, Quantity quantity, Money amount, Money discount, String taxCode) {}

    /**
     * @param estimated 任一分组为降级估算
     */
    record TaxQuote(List<GroupTax> groups, boolean estimated, String provider) {}

    /**
     * @param calculationId 降级估算时为空
     * @param taxByLine lineRef → 行税额
     * @param regulatoryFees 州规定费用（费用代码 → 金额），如科罗拉多零售配送费；无则为空 Map
     * @param expiresAt 计算的有效期（Stripe Tax 计算 90 天内可提交）
     */
    record GroupTax(
            String groupKey,
            String calculationId,
            Map<String, Money> taxByLine,
            Money freightTax,
            Map<String, Money> regulatoryFees,
            boolean estimated,
            Instant expiresAt,
            Inclusive inclusive) {

        /** 价外税（美国站）：没有价内税明细。 */
        public GroupTax(
                String groupKey,
                String calculationId,
                Map<String, Money> taxByLine,
                Money freightTax,
                Map<String, Money> regulatoryFees,
                boolean estimated,
                Instant expiresAt) {
            this(groupKey, calculationId, taxByLine, freightTax, regulatoryFees, estimated, expiresAt, null);
        }
    }

    /**
     * 价内含税的拆分（中国站 §5.8，变更 cn-#10、#37）：应付税额为 0（taxByLine 各行与 freightTax 为 0），税额含在价格里，按税率拆出，
     * 写在订单行与子单上，供发票与报表用。
     *
     * @param taxByLine lineRef → 价内税额
     * @param rateByLine lineRef → 税率（小数，如 0.13）
     * @param freightTax 运费的价内税额（没有运费时为 0）
     * @param freightRate 运费税率，没有运费时可为 {@code null}
     */
    record Inclusive(
            Map<String, Money> taxByLine,
            Map<String, java.math.BigDecimal> rateByLine,
            Money freightTax,
            java.math.BigDecimal freightRate) {}

    /**
     * 冲回行：金额为正数。lineRef 必须与提交的那次计算中该行的 lineRef 相同（Stripe 交易行的 reference 来自计算，SUBMIT 复用 CONFIRM 的
     * calculationId 时即计价行键；交易须在订单行保存它），运费行为 SHIPPING:{子单号}（映射为 Stripe 的 shipping_cost）。
     * 全部行与运费按原额冲回且此前无冲回时整笔冲回（含州规定费用），否则按行部分冲回（变更 #55）。
     */
    record TaxReverseLine(String lineRef, Money taxableAmount, Money taxAmount) {}
}
