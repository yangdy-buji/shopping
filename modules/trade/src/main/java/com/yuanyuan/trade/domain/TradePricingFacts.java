package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.fulfillment.api.PickupApi;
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
 *
 * <p>写入方（按 StepOrder）：OfferCheckStep（3）写 {@link #offers}；LimitCheckStep（5）写 {@link #maxPurchasable}；
 * SplitStep（20）写 {@link #warehouses}、{@link #previewWarehouse}、{@link #lowStock}、{@link #shippingOptions}、{@link #estimates}
 * （GiftStep（35）为赠品行补写预演仓，赠品单独成组时补写该分组的配送方式与预计送达）；
 * OrderPromotionStep（30）写 {@link #quoteRequest}、{@link #quoteResult}、{@link #promoOutcomes}；TaxStep（60）写 {@link #taxInputDigest}、
 * {@link #taxResultForReuse}。读取方：CheckoutViews 组装结算页（分组、预计送达、券候选），CheckoutCalculator 写计价快照，
 * OrderPlacementService 落单（lowStock 决定付款时限、quoteRequest 用于营销 lock、estimates 写承诺发货 / 送达）。
 *
 * <p>选仓相关：{@link #previewWarehouse} 是 previewSourcing（不锁库存）的结果，只用于预拆单与展示；提交时以 sourceAndLock 的
 * 实际分配为准（04-库存“交互校验补充：选仓预演”）。非线程安全，一个实例只属于一次计价。
 */
public final class TradePricingFacts {

    public final Map<Long, OfferSnapshotView> offers = new HashMap<>();
    public final Map<Long, StockApi.WarehouseBrief> warehouses = new HashMap<>();
    /**
     * lineKey → 预演的仓库（不可配送为空）。按计价行记录（不是 offerId）：同一 offer 出现在多行（如主商品与同款赠品）时可能分到不同仓
     * （iteration-4 #280）。SplitStep 写商品行，GiftStep 写赠品行。
     */
    public final Map<String, Long> previewWarehouse = new HashMap<>();

    /** 含送装一体 / 送货升级服务的主商品行键 → 服务类型：服务方到仓提货（SHIP_MODE = PROVIDER_DELIVERY，选仓带 requiredServiceCoverage）。 */
    public final Map<String, com.yuanyuan.common.model.ServiceType> providerDelivery = new HashMap<>();

    /** 到店自提（cn-#144）：这一单能不能自提、买家选没选；没有可自提门店时为空。SplitStep 写。 */
    public Pickup pickup;

    /** 只能到店自提的实物行（生鲜，cn-#147）；不为空时不能走快递，与自提开关、门店是否可用无关。 */
    public List<String> pickupOnlyLines = List.of();

    /**
     * @param store 选中的（没选时为第一家）门店；选过的门店已不可用时为空
     * @param reason 不可自提的原因（{@link #SERVICE_ITEMS} 等），可自提为空
     * @param shortLineKeys 造成不可自提的商品行：门店发货点不够，或不支持自提
     */
    public record Pickup(PickupApi.PickupStore store, boolean selected, String reason, List<String> shortLineKeys) {
        public static final String STORE_UNAVAILABLE = "STORE_UNAVAILABLE";
        public static final String MULTIPLE_SELLERS = "MULTIPLE_SELLERS";
        public static final String SERVICE_ITEMS = "SERVICE_ITEMS";
        /** 有商品带“不支持自提”标签 {@code plat.no_pickup}。 */
        public static final String ITEM_EXCLUDED = "ITEM_EXCLUDED";

        public static final String STOCK_SHORT = "STOCK_SHORT";
    }

    /** 同城即时配送（cn-#170）：这一单能不能送、买家选没选；没有开通的门店时为空。SplitStep 写。 */
    public Instant instant;

    /**
     * @param store 送货的门店（不能送时为最近的一家）；已没有可用门店时为空
     * @param reason 不能即时配送的原因：{@link com.yuanyuan.fulfillment.api.InstantApi} 的常量或本类的；能送为空
     * @param lineKeys 造成不能送的商品行（门店不够，或不支持即时配送）
     */
    public record Instant(
            com.yuanyuan.fulfillment.api.InstantApi.InstantStore store,
            boolean selected,
            String reason,
            List<String> lineKeys) {
        public static final String STORE_UNAVAILABLE = "STORE_UNAVAILABLE";
        public static final String NO_ADDRESS = "NO_ADDRESS";
        public static final String MULTIPLE_SELLERS = "MULTIPLE_SELLERS";
        public static final String SERVICE_ITEMS = "SERVICE_ITEMS";
        /** 有商品带“不支持即时配送”标签 {@code plat.no_instant}。 */
        public static final String ITEM_EXCLUDED = "ITEM_EXCLUDED";

        public static final String STOCK_SHORT = "STOCK_SHORT";
        /** 商品金额没到起送价。 */
        public static final String BELOW_MINIMUM = "BELOW_MINIMUM";

        public static final String TOO_HEAVY = "TOO_HEAVY";
    }

    /** 买家选的从门店出货的方式 PICKUP / INSTANT，且门店仍可用；快递为空。 */
    public String storeMethod() {
        if (pickup != null && pickup.selected() && pickup.store() != null) {
            return SplitPlanner.PICKUP;
        }
        return instant != null && instant.selected() && instant.store() != null ? SplitPlanner.INSTANT : null;
    }

    /** 选了从门店出货：只在它的发货点分配库存；否则为空，按规则链选仓。 */
    public Long storeWarehouse() {
        String method = storeMethod();
        if (method == null) {
            return null;
        }
        return SplitPlanner.PICKUP.equals(method)
                ? pickup.store().warehouseId()
                : instant.store().warehouseId();
    }

    /** 选仓预演返回的低库存信号：为真时下单付款时限缩为 trade.pay-timeout-low-stock（默认 5 分钟），并作为风控输入（专题 14 §4）。 */
    public boolean lowStock;
    /** groupKey → 该分组可选配送方式（实物分组为 STANDARD / EXPEDITED、中国站只有 STANDARD，虚拟分组为空；一期未按运费模板或承运限制过滤）。 */
    public final Map<String, List<String>> shippingOptions = new LinkedHashMap<>();
    /** groupKey → 预计送达（履约 estimateDelivery）。 */
    public final Map<String, Estimate> estimates = new LinkedHashMap<>();
    /** lineKey → 该行最多可买数量（min(可售量, 限购余量)），结算页数量步进器上限用。 */
    public final Map<String, Quantity> maxPurchasable = new HashMap<>();
    /** 优惠码校验结论：code → (valid, 原因码与文案 key)。 */
    public final Map<String, PromoOutcome> promoOutcomes = new LinkedHashMap<>();
    /** 最后一次营销试算的请求（提交时以同一请求调 lock）。 */
    public com.yuanyuan.promotion.api.PromotionCalcApi.QuoteRequest quoteRequest;
    /** 最后一次营销试算结果（结算页券候选、选中的券）。 */
    public com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult quoteResult;

    /** 本次计税输入摘要（收货地址 + 应税行金额 + 分组发货地等，pricing-core TaxBases）；存入计价快照，下次计价摘要相同则复用税务结果。 */
    public String taxInputDigest;
    /** 本次实际采用的税务结果（新算或复用），随计价快照保存，供 SUBMIT 摘要一致时复用 calculationId、不再调外部税务引擎。 */
    public TaxResult taxResultForReuse;

    /**
     * @param shipBy 承诺发货日（发货仓业务日，履约 estimateDelivery；迭代 3 起写入 promised_ship_by）
     * @param carrierCode 日期来自承运商时为它的标准码（SF，cn-#126），按平台时效表估算时为空
     */
    public record Estimate(
            LocalDate earliest, LocalDate latest, boolean beforeCutoff, LocalDate shipBy, String carrierCode) {}

    /**
     * 营销优惠码校验结论的转述（提示文案 I18N 第二阶段 · 交易，iteration-4 #292）：message 为英文兜底，messageKey + args 由结算页按 Locale 解析；
     * reason 为营销原因码（APPLIED / INVALID / EXPIRED …）。
     */
    public record PromoOutcome(
            String code, boolean valid, String message, String reason, String messageKey, List<String> args) {
        public PromoOutcome {
            args = args == null ? List.of() : List.copyOf(args);
        }
    }
}
