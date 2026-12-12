package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.BuyerIdentity;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.LimitLine;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.LineVerdict;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 5 LIMIT_CHECK：单笔与每人周期限购只校验不计数（计数在提交时由 {@link PurchaseLimitService#reserve} 完成）；同时按可售量给出行的最大可买数量
 * （“查询库存做提示，不预占”）。DISPLAY / CART 跳过（购物车的数量截断由购物车服务完成）。
 *
 * <p>只针对 GOODS 行（限购按 offer、只计 GOODS 行，06-交易“提交订单”第 2 步；赠品与服务不受限购）。产出：
 * <ul>
 *   <li>LIMIT_EXCEEDED（SUBMIT 阻断）：超过单笔或每人周期限购，文案区分 perOrder / perCustomer；</li>
 *   <li>OUT_OF_STOCK：所有仓合计可分配量（可售 − 安全库存）不足，只做提示——真正的防超卖在提交时 sourceAndLock 的条件更新；</li>
 *   <li>{@code TradePricingFacts.maxPurchasable}：min(限购余量, 可分配量)，结算页数量上限。</li>
 * </ul>
 * 设计：06-交易“计价流水线”LimitCheckStep；专题 14-防恶意占库存与限购 §3。不改金额。
 */
@Component
public class LimitCheckStep implements PriceStep {

    private final PurchaseLimitService limits;
    private final StockQueryApi stock;
    private final FulfillmentApi fulfillment;

    LimitCheckStep(PurchaseLimitService limits, StockQueryApi stock, FulfillmentApi fulfillment) {
        this.limits = limits;
        this.stock = stock;
        this.fulfillment = fulfillment;
    }

    @Override
    public int order() {
        return StepOrder.LIMIT_CHECK;
    }

    @Override
    public boolean enabledFor(PricingMode mode) {
        return mode.full();
    }

    /**
     * 限购与可售量校验（只读，不加计数；计数在落单事务内原子完成）：对商品行按限购规则得出可买上限，再与可售库存取小
     * （数字凭证按凭证池可用数，服务券不限库存），写入 maxPurchasable。库存不足提示 OUT_OF_STOCK（凭证不足在提交时阻断），
     * 超过限购提示 LIMIT_EXCEEDED（单笔或每人）。
     */
    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        List<LimitLine> lines = new ArrayList<>();
        for (PriceLine l : ctx.lines()) {
            OfferSnapshotView o = t.facts().offers.get(l.offerId());
            if (l.itemType() == ItemType.GOODS && o != null) {
                lines.add(new LimitLine(
                        l.lineKey(), null, 0, o.sellerId(), o.offerId(), o.productId(), o.categoryId(), l.quantity()));
            }
        }
        if (lines.isEmpty()) {
            return;
        }
        // 只读校验：读 Redis 计数与 purchase_record，不加计数；计数在 OrderPlacementService 落单事务内原子完成
        Map<String, LineVerdict> verdicts = limits.check(identity(t), lines, ctx.at());
        Map<Long, BigDecimal> sellable = sellable(lines);
        // 数字凭证（迭代 5 切片 5A，变更 iteration-5 #21）：可售量 = 凭证池可用数，不足时 SUBMIT 阻断（付款后没有凭证可发）
        Set<Long> credentialOffers = new HashSet<>();
        for (LimitLine l : lines) {
            OfferSnapshotView o = t.facts().offers.get(l.offerId());
            if (o != null && o.fulfillmentType() == FulfillmentType.CREDENTIAL) {
                credentialOffers.add(l.offerId());
            } else if (o != null && o.fulfillmentType() == FulfillmentType.VOUCHER) {
                sellable.remove(l.offerId()); // 服务券不限库存（专题“虚拟商品与租赁”：可配置为不限库存，一期不限）
            }
        }
        if (!credentialOffers.isEmpty()) {
            fulfillment
                    .credentialAvailability(List.copyOf(credentialOffers))
                    .forEach((offerId, n) -> sellable.put(offerId, BigDecimal.valueOf(n)));
        }
        for (LimitLine l : lines) {
            LineVerdict v = verdicts.get(l.lineKey());
            Quantity max = v == null ? null : v.maxPurchasable();
            BigDecimal avail = sellable.get(l.offerId());
            if (avail != null) {
                // 一期只允许整数数量（数量字段为 DECIMAL(18,3) 为非标品预留），可买上限向下取整
                Quantity byStock = new Quantity(avail.max(BigDecimal.ZERO).setScale(0, RoundingMode.DOWN));
                max = max == null || byStock.compareTo(max) < 0 ? byStock : max;
                if (byStock.compareTo(l.quantity()) < 0 && credentialOffers.contains(l.offerId())) {
                    ctx.warn(PriceWarnings.keyed(
                            PriceWarnings.OUT_OF_STOCK,
                            l.lineKey(),
                            byStock.isZero() ? null : PriceWarnings.V_LIMITED,
                            true,
                            byStock));
                } else if (byStock.compareTo(l.quantity()) < 0) {
                    ctx.warn(
                            byStock.isZero()
                                    ? PriceWarnings.of(PriceWarnings.OUT_OF_STOCK, l.lineKey())
                                    : PriceWarnings.variant(
                                            PriceWarnings.OUT_OF_STOCK, l.lineKey(), PriceWarnings.V_LIMITED, byStock));
                }
            }
            if (max != null) {
                t.facts().maxPurchasable.put(l.lineKey(), max);
            }
            if (v != null && v.exceeded(l.quantity())) {
                ctx.warn(PriceWarnings.variant(
                        PriceWarnings.LIMIT_EXCEEDED,
                        l.lineKey(),
                        v.perCustomer() ? PriceWarnings.V_PER_CUSTOMER : PriceWarnings.V_PER_ORDER,
                        v.limit(),
                        v.maxPurchasable()));
            }
        }
    }

    /** offerId → 各仓可分配量之和（available − safetyStock，单仓不足按 0 计）；口径与库存“有货”判定一致（04-库存“领域事件”）。 */
    private Map<Long, BigDecimal> sellable(List<LimitLine> lines) {
        Map<Long, BigDecimal> out = new HashMap<>();
        List<Long> ids = lines.stream().map(LimitLine::offerId).distinct().toList();
        for (StockQueryApi.OfferStockView v : stock.batchGetStock(ids)) {
            BigDecimal s = BigDecimal.ZERO;
            for (StockQueryApi.WarehouseStockView w : v.byWarehouse()) {
                s = s.add(w.available().subtract(w.safetyStock()).max(BigDecimal.ZERO));
            }
            out.put(v.offerId(), s);
        }
        return out;
    }

    /**
     * 限购计数维度：账号 + 收货地址归一化哈希 + 设备哈希（专题 14 §3，防止换账号绕过）；游客（buyerId 为空）返回 null，只校验单笔上限。
     * 地址与设备只以 SHA-256 摘要参与，不出现明文。
     */
    static BuyerIdentity identity(TradePriceContext t) {
        if (t.buyerId() == null) {
            return null;
        }
        String address =
                t.input().receiver() == null ? null : t.input().receiver().normalizedHash();
        String device = t.input().deviceId() == null || t.input().deviceId().isBlank()
                ? null
                : Hashes.sha256Hex(t.input().deviceId());
        return new BuyerIdentity(t.buyerId(), address, device);
    }
}
