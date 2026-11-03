package com.yuanyuan.product.application.review;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.product.infrastructure.review.ReviewStore.EligibilityRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.ProductFacts;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/**
 * 可评价资格（设计“谁能评、何时评”；迭代 5 切片 5B）：由事件驱动生成，评价模块不反查交易模块。
 * <ul>
 *   <li>实物：OrderCompleted（子单完成，含超时自动确认与运营代为完成）的 GOODS 行；赠品与服务行不生成；虚拟子单（deliveryBy 为空）
 *       按设计在首次核销 / 凭证发放后生成，依赖切片 5A 的 VoucherRedeemed / FulfillmentSucceeded（变更 iteration-5 #34）；</li>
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

    ReviewEligibilityListener(ReviewCore core, ConsumedEventGuard guard) {
        this.core = core;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(OrderCompleted e) {
        if (e.deliveryBy() == null || e.lines() == null || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        List<OrderLineBrief> goods =
                e.lines().stream().filter(l -> GOODS.equals(l.itemType())).toList();
        if (goods.isEmpty()) {
            return;
        }
        Map<Long, ProductFacts> products =
                core
                        .store
                        .products(goods.stream()
                                .map(OrderLineBrief::productId)
                                .distinct()
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(ProductFacts::productId, Function.identity()));
        Instant from = e.completedAt() == null ? e.occurredAt() : e.completedAt();
        LocalDateTime eligibleFrom = LocalDateTime.ofInstant(from, ZoneOffset.UTC);
        LocalDateTime expiresAt = eligibleFrom.plusDays(core.eligibleDays());
        LocalDateTime now = core.now();
        for (OrderLineBrief l : goods) {
            ProductFacts p = products.get(l.productId());
            if (p == null || !GOODS.equals(p.productType())) {
                continue;
            }
            ReviewCore.Snapshot snap = new ReviewCore.Snapshot(
                    l.title() == null ? p.title() : l.title(),
                    variantText(p.variantAttrs()),
                    l.image() == null ? p.mainImage() : l.image());
            core.store.insertEligibility(
                    new EligibilityRow(
                            l.itemId(),
                            l.orderNo() == null ? e.bizNo() : l.orderNo(),
                            e.userId(),
                            e.sellerId(),
                            l.productId(),
                            p.familyId(),
                            l.offerId(),
                            core.s.write(snap),
                            "ORDER_COMPLETED",
                            incentiveSource(l),
                            eligibleFrom,
                            expiresAt,
                            "OPEN",
                            null),
                    now);
        }
    }

    /** 激励来源（系统判定，买家不能填写）：实付为 0 的商品行视为免费获得。 */
    static String incentiveSource(OrderLineBrief l) {
        Money pay = l.payAmount();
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
