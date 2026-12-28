package com.yuanyuan.product.application.review;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.events.fulfillment.VoucherRedeemed;
import com.yuanyuan.events.fulfillment.VoucherRedemptionReversed;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.infrastructure.review.ReviewEligibilityStore.EligibilityRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.ProductFacts;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/**
 * 可评价资格（设计“谁能评、何时评”；迭代 5 切片 5B）：由事件驱动生成，评价模块不反查交易模块。
 * <ul>
 *   <li>实物：OrderCompleted（子单完成，含超时自动确认与运营代为完成）的 GOODS 行；赠品与服务行不生成；</li>
 *   <li>服务券：VoucherRedeemed（firstRedemption）；数字凭证：FulfillmentSucceeded（type = CREDENTIAL）；虚拟子单的 OrderCompleted 不生成（变更 iteration-5 #34）；</li>
 *   <li>测试单与限定受众的商品不能评价（变更 iteration-5 #1056）；</li>
 *   <li>款与规格快照取本模块的 product 表（订单行只有 productId）；</li>
 *   <li>激励判定（#40）：实付为 0 的商品行（免费获得的商品）记 incentive_source = FREE_PRODUCT，评价标注“激励评价”。</li>
 * </ul>
 * 按 eventId 幂等（ConsumedEventGuard），同一订单行只生成一次（主键 item_id）。
 */
@Component
class ReviewEligibilityListener {

    static final String GOODS = "GOODS";
    static final String CONSUMER = "product.review.eligibility";
    static final String FREE_PRODUCT = "FREE_PRODUCT";

    private static final TypeReference<List<Map<String, Object>>> ATTRS = new TypeReference<>() {};

    private final ReviewCore core;
    private final ConsumedEventGuard guard;
    private final ProductBuyerApi buyerProducts;

    ReviewEligibilityListener(ReviewCore core, ConsumedEventGuard guard, ProductBuyerApi buyerProducts) {
        this.buyerProducts = buyerProducts;
        this.core = core;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(OrderCompleted e) {
        if (OrderCompleted.UNCOLLECTED.equals(e.completeType())) {
            return; // 自提逾期未取：没有拿到货，不能评价（cn-#149）
        }
        if (e.deliveryBy() == null || e.lines() == null || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        List<OrderLineBrief> goods = e.lines().stream()
                .filter(l -> GOODS.equals(l.itemType()) && !ExtAudience.isTest(l.tagsOrEmpty()))
                .toList();
        if (goods.isEmpty()) {
            return;
        }
        Map<Long, ProductFacts> products = products(
                goods.stream().map(OrderLineBrief::productId).distinct().toList());
        Instant from = e.completedAt() == null ? e.occurredAt() : e.completedAt();
        for (OrderLineBrief l : goods) {
            ProductFacts p = products.get(l.productId());
            if (p != null && GOODS.equals(p.productType())) {
                open(
                        l.itemId(),
                        l.orderNo() == null ? e.bizNo() : l.orderNo(),
                        e.userId(),
                        e.sellerId(),
                        p,
                        l.offerId(),
                        l.title(),
                        l.image(),
                        incentiveSource(l.payAmount()),
                        from,
                        "ORDER_COMPLETED");
            }
        }
    }

    /** 服务券：首次核销之后可评（未使用无法评价服务质量）；同一行多张券只生成一次（主键 item_id）。 */
    @ApplicationModuleListener
    void on(VoucherRedeemed e) {
        if (!e.firstRedemption() || e.productId() == null || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        ProductFacts p = products(List.of(e.productId())).get(e.productId());
        if (p != null) {
            open(
                    e.itemId(),
                    e.orderNo(),
                    e.buyerId(),
                    e.sellerId(),
                    p,
                    e.offerId(),
                    e.title(),
                    null,
                    incentiveSource(e.payAmount()),
                    e.occurredAt(),
                    "VOUCHER_FIRST_REDEEMED");
        }
    }

    /** 撤销核销后这一行没有任何券核销过：资格收回（已写了评价的不动）；再次核销时 firstRedemption 为 true，重新生成。 */
    @ApplicationModuleListener
    void on(VoucherRedemptionReversed e) {
        if (e.noRedemptionLeft() && e.itemId() > 0 && guard.firstTime(e.eventId(), CONSUMER)) {
            core.eligibilities.deleteOpenEligibility(e.itemId(), "VOUCHER_FIRST_REDEEMED");
        }
    }

    /** 数字凭证：发放完成之后可评。服务券的发券不生成资格（等首次核销）。 */
    @ApplicationModuleListener
    void on(FulfillmentSucceeded e) {
        if (e.type() != FulfillmentType.CREDENTIAL || e.lines() == null || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        Map<Long, ProductFacts> products = products(e.lines().stream()
                .map(FulfillmentSucceeded.Line::productId)
                .distinct()
                .toList());
        Instant from = e.fulfilledAt() == null ? e.occurredAt() : e.fulfilledAt();
        for (FulfillmentSucceeded.Line l : e.lines()) {
            ProductFacts p = products.get(l.productId());
            if (p != null) {
                open(
                        l.itemId(),
                        e.orderNo(),
                        e.buyerId(),
                        e.sellerId(),
                        p,
                        l.offerId(),
                        l.title(),
                        null,
                        incentiveSource(l.payAmount()),
                        from,
                        "CREDENTIAL_ISSUED");
            }
        }
    }

    /** 服务券与凭证的事件不带下单标签，按产品现在是否限定受众排除测试商品。 */
    private Map<Long, ProductFacts> products(List<Long> ids) {
        Set<Long> restricted = buyerProducts.hiddenProducts(ids, Set.of());
        return core.store.products(ids).stream()
                .filter(p -> !restricted.contains(p.productId()))
                .collect(Collectors.toMap(ProductFacts::productId, Function.identity()));
    }

    private void open(
            long itemId,
            String orderNo,
            long userId,
            long sellerId,
            ProductFacts p,
            Long offerId,
            String title,
            String image,
            String incentive,
            Instant from,
            String source) {
        LocalDateTime eligibleFrom = LocalDateTime.ofInstant(from, ZoneOffset.UTC);
        ReviewCore.Snapshot snap = new ReviewCore.Snapshot(
                title == null ? p.title() : title,
                variantText(p.variantAttrs()),
                image == null ? p.mainImage() : image);
        core.eligibilities.insertEligibility(
                new EligibilityRow(
                        itemId,
                        orderNo,
                        userId,
                        sellerId,
                        p.productId(),
                        p.familyId(),
                        offerId == null ? 0L : offerId,
                        core.s.write(snap),
                        source,
                        incentive,
                        eligibleFrom,
                        eligibleFrom.plusDays(core.eligibleDays()),
                        "OPEN",
                        null),
                core.now());
    }

    /** 激励来源（系统判定，买家不能填写）：实付为 0 的商品行视为免费获得。 */
    static String incentiveSource(Money pay) {
        return pay != null && pay.amount().signum() == 0 ? FREE_PRODUCT : null;
    }

    String variantText(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            List<Map<String, Object>> attrs = core.s.readList(json, ATTRS);
            String text = attrs.stream()
                    .map(a -> a.get("value"))
                    .filter(Objects::nonNull)
                    .map(String::valueOf)
                    .collect(Collectors.joining(", "));
            return text.isBlank() ? null : text;
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
