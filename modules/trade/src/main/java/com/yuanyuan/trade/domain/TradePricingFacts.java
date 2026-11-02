package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.TaxResult;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交易步骤在一次计价内产生的、明细之外的事实（结算页展示与落单需要）：offer 快照、选仓预演、分组可选配送方式与预计送达、
 * 营销优惠码结论、按行的最大可买数量、税务输入摘要。只在一次计价内可变。
 */
public final class TradePricingFacts {

    public final Map<Long, OfferSnapshotView> offers = new HashMap<>();
    public final Map<Long, StockApi.WarehouseBrief> warehouses = new HashMap<>();
    /** offerId → 预演的仓库（不可配送为空）。 */
    public final Map<Long, Long> previewWarehouse = new HashMap<>();

    public boolean lowStock;
    public final Map<String, List<String>> shippingOptions = new LinkedHashMap<>();
    public final Map<String, Estimate> estimates = new LinkedHashMap<>();
    public final Map<String, Quantity> maxPurchasable = new HashMap<>();
    /** 优惠码校验结论：code → (valid, message)。 */
    public final Map<String, PromoOutcome> promoOutcomes = new LinkedHashMap<>();
    /** 最后一次营销试算的请求（提交时以同一请求调 lock）。 */
    public com.yuanyuan.promotion.api.PromotionCalcApi.QuoteRequest quoteRequest;
    /** 最后一次营销试算结果（结算页券候选、选中的券）。 */
    public com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult quoteResult;

    public String taxInputDigest;
    public TaxResult taxResultForReuse;

    /** @param shipBy 承诺发货日（发货仓业务日，履约 estimateDelivery；迭代 3 起写入 promised_ship_by） */
    public record Estimate(LocalDate earliest, LocalDate latest, boolean beforeCutoff, LocalDate shipBy) {}

    public record PromoOutcome(String code, boolean valid, String message) {}
}
