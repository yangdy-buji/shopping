package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShippingCostView;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 运费成本调整：承运商补收（{@link TrackingService}）与揽收后查到的实际运费（cn-#126）共用 {@link #adjust}，
 * 都累加 cost_adjustment 并发 ShippingLabelCharged（ADJUSTMENT），结算据此记账。
 *
 * <p>实际运费：只查包裹自己的打单提供方，且它有 SHIPPING_COST 能力。差额 = 实际合计 −（打单运费 + 已有调整），
 * 与 actual_cost_at 在同一事务里条件更新，所以每个包裹只记一次。没查到或查询失败都算一次，隔一段再查，到上限记 ALERT。
 */
@Component
class ShippingCosts {

    private static final Logger log = LoggerFactory.getLogger(ShippingCosts.class);
    static final String FLAG = "fulfillment.actual-shipping-cost";
    static final String FIRST_DELAY = FLAG + ".first-delay";
    static final String RETRY_INTERVAL = FLAG + ".retry-interval";
    static final String MAX_ATTEMPTS = FLAG + ".max-attempts";
    static final String BATCH_SIZE = FLAG + ".batch-size";

    private final FulfillmentStore s;
    private final ChannelLogisticsApi channel;
    private final FeatureFlags flags;
    private final TransactionTemplate tx;

    ShippingCosts(FulfillmentStore s, ChannelLogisticsApi channel, FeatureFlags flags, TransactionTemplate tx) {
        this.s = s;
        this.channel = channel;
        this.flags = flags;
        this.tx = tx;
    }

    /** 累加运费成本并发事件；在调用方事务内。 */
    void adjust(PackageRow p, Money difference) {
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .setSql("cost_adjustment = cost_adjustment + {0}", difference.amount())
                        .set("updated_at", s.nowLdt())
                        .eq("package_no", p.packageNo));
        boolean ret = !FulfillmentStore.outbound(p);
        s.publish(new ShippingLabelCharged(
                DomainEvent.newEventId(),
                p.packageNo,
                s.now(),
                p.packageNo,
                ret ? null : p.orderNo,
                ret ? p.bizNo : null,
                p.sellerId,
                p.provider,
                "ADJUSTMENT",
                difference,
                difference,
                s.bizCodeOfPackage(p)));
    }

    /** 查一批已揽收包裹的实际运费；返回入账的包裹数。查询在事务之外。 */
    int collect() {
        if (!flags.isOn(FLAG)) {
            return 0;
        }
        List<String> providers = channel.providerOptions().stream()
                .map(ChannelLogisticsApi.ProviderOption::code)
                .filter(this::reportsCost)
                .toList();
        if (providers.isEmpty()) {
            return 0;
        }
        int maxAttempts = Math.max(1, s.config.getInt(MAX_ATTEMPTS, 10));
        int recorded = 0;
        for (PackageRow p : due(providers, maxAttempts)) {
            JobRound.item();
            try {
                Optional<ShippingCostView> cost = channel.queryShippingCost(p.provider, p.carrierCode, p.trackingNo);
                if (cost.isPresent()) {
                    if (Boolean.TRUE.equals(tx.execute(t -> record(p.packageNo, cost.get())))) {
                        recorded++;
                    }
                    continue;
                }
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn(
                        "shipping cost query failed: package={} error={}",
                        p.packageNo,
                        e.getClass().getSimpleName());
            }
            tx.executeWithoutResult(t -> postpone(p, maxAttempts));
        }
        return recorded;
    }

    /** 接入包没加载时查能力会抛出：只跳过这一家。 */
    private boolean reportsCost(String provider) {
        try {
            return channel.reportsShippingCost(provider);
        } catch (RuntimeException e) {
            log.warn("logistics provider {} skipped for shipping cost: {}", provider, e.toString());
            return false;
        }
    }

    private List<PackageRow> due(List<String> providers, int maxAttempts) {
        LocalDateTime now = s.nowLdt();
        LocalDateTime pickedUpBefore =
                FulfillmentStore.ldt(s.now().minus(s.config.getDuration(FIRST_DELAY, Duration.ofHours(24))));
        return s.packages.selectList(new QueryWrapper<PackageRow>()
                .in("provider", providers)
                .isNull("actual_cost_at")
                .lt("picked_up_at", pickedUpBefore)
                .lt("cost_query_attempts", maxAttempts)
                .ne("status", PackageStatus.VOIDED.name())
                .isNotNull("tracking_no")
                .and(w -> w.isNull("cost_next_query_at").or().le("cost_next_query_at", now))
                .orderByAsc("picked_up_at")
                .last("LIMIT %d".formatted(Math.max(1, s.config.getInt(BATCH_SIZE, 50)))));
    }

    /** 记实际运费与差额；已记过或已作废的不动。 */
    private boolean record(String packageNo, ShippingCostView cost) {
        PackageRow p = s.pkgForUpdate(packageNo);
        if (p.actualCostAt != null || PackageStatus.VOIDED.name().equals(p.status)) {
            return false;
        }
        Money total = cost.total();
        if (!total.currency().getCurrencyCode().equals(p.currency)) {
            throw new IllegalStateException("shipping cost currency differs from the package: " + packageNo);
        }
        int updated = s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("actual_cost", total.amount())
                        .set("charged_weight_oz", cost.chargedWeightOz())
                        .set("actual_cost_at", s.nowLdt())
                        .set("updated_at", s.nowLdt())
                        .setSql("cost_query_attempts = cost_query_attempts + 1")
                        .eq("package_no", packageNo)
                        .isNull("actual_cost_at"));
        if (updated == 0) {
            return false;
        }
        BigDecimal booked = Objects.requireNonNullElse(p.postageCost, BigDecimal.ZERO)
                .add(Objects.requireNonNullElse(p.costAdjustment, BigDecimal.ZERO));
        Money difference = total.minus(Money.of(booked, total.currency()));
        if (!difference.isZero()) {
            adjust(p, difference);
        }
        return true;
    }

    private void postpone(PackageRow p, int maxAttempts) {
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .setSql("cost_query_attempts = cost_query_attempts + 1")
                        .set(
                                "cost_next_query_at",
                                FulfillmentStore.ldt(
                                        s.now().plus(s.config.getDuration(RETRY_INTERVAL, Duration.ofHours(24)))))
                        .eq("package_no", p.packageNo)
                        .isNull("actual_cost_at"));
        if (Objects.requireNonNullElse(p.costQueryAttempts, 0) + 1 >= maxAttempts) {
            log.warn("ALERT actual shipping cost not found, check the carrier bill: package={}", p.packageNo);
        }
    }
}
