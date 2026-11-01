package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.api.PriceType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 写入规则（价格模型“取价规则与唯一性”）：把一次改价落成“新行 + 对已有行的截断或取消”，保证同类型正常只命中一行。
 * <ul>
 *   <li>REGULAR：以 start（空或已过去取 now）生效，不带结束时间；把覆盖 start 的上一条 REGULAR 的 end_at 截到 start，
 *       取消 start 之后已排期的 REGULAR（后下达的指令为准）
 *   <li>SALE：必须带开始与结束时间，结束晚于开始且晚于 now；开始已过去取 now；与未取消的其他 SALE 窗口重叠即拒绝；
 *       须已有标准售价
 *   <li>COST：立即生效，截断上一条 COST
 *   <li>MSRP 不经这里（走提交与核验）
 * </ul>
 */
public final class PricePlanner {

    private PricePlanner() {}

    /** 截断：把 lineId 的 end_at 改为 newEnd。 */
    public record Truncate(long lineId, Instant newEnd) {}

    /**
     * @param startAt 新行生效时刻
     * @param status 新行状态：已生效 ACTIVE，未来生效 SCHEDULED
     */
    public record Plan(
            PriceType type,
            Money amount,
            Instant startAt,
            Instant endAt,
            PriceStatus status,
            List<Truncate> truncations,
            List<Long> cancellations) {

        public boolean effectiveNow() {
            return status == PriceStatus.ACTIVE;
        }
    }

    public static Plan plan(
            PriceType type, Money amount, Instant startAt, Instant endAt, List<PriceLine> existing, Instant now) {
        requirePositive(amount);
        return switch (type) {
            case REGULAR -> planRegular(amount, startAt, endAt, existing, now);
            case SALE -> planSale(amount, startAt, endAt, existing, now);
            case COST -> planCost(amount, existing, now);
            case MSRP -> throw new BizException(PriceError.PRICE_TYPE_NOT_ALLOWED);
        };
    }

    public static void requirePositive(Money amount) {
        if (amount == null || !amount.isPositive()) {
            throw new BizException(PriceError.PRICE_INVALID_AMOUNT);
        }
    }

    private static Plan planRegular(
            Money amount, Instant startAt, Instant endAt, List<PriceLine> existing, Instant now) {
        if (endAt != null) {
            // 标准售价不能有结束时间，否则会留下没有价格的空档
            throw new BizException(PriceError.PRICE_INVALID_WINDOW);
        }
        Instant start = startAt == null || startAt.isBefore(now) ? now : startAt;
        List<Truncate> truncations = new ArrayList<>();
        List<Long> cancellations = new ArrayList<>();
        for (PriceLine l : existing) {
            if (l.type() != PriceType.REGULAR || l.canceled()) {
                continue;
            }
            if (l.startAt() != null && !l.startAt().isBefore(start)) {
                cancellations.add(l.id());
            } else if (l.endAt() == null || l.endAt().isAfter(start)) {
                truncations.add(new Truncate(l.id(), start));
            }
        }
        PriceStatus status = start.isAfter(now) ? PriceStatus.SCHEDULED : PriceStatus.ACTIVE;
        return new Plan(PriceType.REGULAR, amount, start, null, status, truncations, cancellations);
    }

    private static Plan planSale(Money amount, Instant startAt, Instant endAt, List<PriceLine> existing, Instant now) {
        if (startAt == null || endAt == null || !endAt.isAfter(startAt) || !endAt.isAfter(now)) {
            throw new BizException(PriceError.PRICE_INVALID_WINDOW);
        }
        Instant start = startAt.isBefore(now) ? now : startAt;
        PriceWindow window = new PriceWindow(start, endAt);
        boolean hasRegular = false;
        for (PriceLine l : existing) {
            if (l.canceled()) {
                continue;
            }
            if (l.type() == PriceType.REGULAR) {
                hasRegular = true;
            } else if (l.type() == PriceType.SALE && l.window().overlaps(window)) {
                throw new BizException(PriceError.PRICE_SALE_OVERLAP);
            }
        }
        if (!hasRegular) {
            throw new BizException(PriceError.PRICE_REGULAR_REQUIRED);
        }
        PriceStatus status = start.isAfter(now) ? PriceStatus.SCHEDULED : PriceStatus.ACTIVE;
        return new Plan(PriceType.SALE, amount, start, endAt, status, List.of(), List.of());
    }

    private static Plan planCost(Money amount, List<PriceLine> existing, Instant now) {
        List<Truncate> truncations = existing.stream()
                .filter(l -> l.type() == PriceType.COST
                        && !l.canceled()
                        && (l.endAt() == null || l.endAt().isAfter(now)))
                .map(l -> new Truncate(l.id(), now))
                .toList();
        return new Plan(PriceType.COST, amount, now, null, PriceStatus.ACTIVE, truncations, List.of());
    }
}
