package com.yuanyuan.agent.application.actions;

import com.yuanyuan.aftersale.api.AftersaleAdminApi;
import com.yuanyuan.aftersale.api.AftersaleAdminApi.PlatformAftersaleCommand;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.agent.api.ActionPolicyAdminApi;
import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.agent.infrastructure.ActionRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.trade.api.LineView;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * {@code aftersale.logistics-remedy} 物流异常补发或退款（平台 SPI 计划 AI1 第三批；AI 自动化页「订单、履约与供应链 → 物流异常跟进（丢件）：补发或退款」）。
 * 执行 = {@link AftersaleAdminApi#createOnBehalf}（客服代客发起，原因 NOT_RECEIVED，{@code force = false}：是否需要售后审核仍按现有售后政策判定，
 * 本动作的批准是「代客发起」这一步的人工确认），类型 REFUND_ONLY_SHIPPED（仅退款）或 RESHIP（补发）。
 *
 * <ul>
 *   <li>输入：orderNo、buyerId、packageNo、type、items（itemId、quantity）；金额由代码按订单行实付 × 件数 ÷ 行件数重算，不采信输入；
 *   <li>校验（提交与批准时各一次）：订单存在、行属于该订单且件数不超过行件数；单笔金额 ≤ {@code maxAmount}（缺省 30.00）、该买家本月已生效次数 <
 *       {@code perBuyerPerMonth}（缺省 1）、今天已生效金额 + 本笔 ≤ {@code perDayAmount}（缺省 300.00）——L1 时网关不计数，按生效限额在这里自查；
 *   <li>对象 {@code buyer:<买家 id>}（按买家每月计数）；风险四问：做了收不回、涉及金额、买家可见 → 不可回滚、L1（用户决定 AI1-1）。
 * </ul>
 */
@Component
class LogisticsRemedyAction implements AgentAction<LogisticsRemedyAction.Input, LogisticsRemedyAction.Output> {

    static final String CODE = "aftersale.logistics-remedy";
    static final Set<String> TYPES = Set.of("REFUND_ONLY_SHIPPED", "RESHIP");
    static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");

    record Item(Long itemId, BigDecimal quantity) {}

    record Input(String orderNo, Long buyerId, String packageNo, String type, List<Item> items) {}

    record Output(String orderNo, String aftersaleNo, String type) {}

    private final OpsOrderApi orders;
    private final AftersaleAdminApi aftersale;
    // 延迟取：策略服务经 ActionSupport 依赖 ActionCatalog（收集本动作），直接注入成环
    private final org.springframework.beans.factory.ObjectProvider<ActionPolicyAdminApi> policies;
    private final ActionRepository runs;
    private final Clock clock;

    LogisticsRemedyAction(
            OpsOrderApi orders,
            AftersaleAdminApi aftersale,
            org.springframework.beans.factory.ObjectProvider<ActionPolicyAdminApi> policies,
            ActionRepository runs,
            Clock clock) {
        this.orders = orders;
        this.aftersale = aftersale;
        this.policies = policies;
        this.runs = runs;
        this.clock = clock;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "物流异常补发或退款";
    }

    @Override
    public Class<Input> inputType() {
        return Input.class;
    }

    @Override
    public LimitSpec limits() {
        Map<String, LimitKind> keys = new LinkedHashMap<>();
        keys.put("maxAmount", LimitKind.AMOUNT_PER_CALL);
        keys.put("perBuyerPerMonth", LimitKind.COUNT_PER_TARGET_PER_MONTH);
        keys.put("perDayAmount", LimitKind.AMOUNT_PER_DAY);
        return new LimitSpec(keys);
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(true, true, true, false);
    }

    @Override
    public ValidationResult validate(Input in, BizContext biz) {
        if (in.orderNo() == null
                || in.buyerId() == null
                || in.items() == null
                || in.items().isEmpty()) {
            return ValidationResult.fail("input.incomplete");
        }
        if (!TYPES.contains(in.type())) {
            return ValidationResult.fail("type.notAllowed");
        }
        Optional<OrderDetailView> order = order(in.orderNo());
        if (order.isEmpty()) {
            return ValidationResult.fail("order.notFound");
        }
        List<String> errors = new ArrayList<>();
        Optional<BigDecimal> amount = amount(order.get(), in.items());
        if (amount.isEmpty()) {
            return ValidationResult.fail("items.invalid");
        }
        Map<String, BigDecimal> limits =
                policies.getObject().effectiveLimits(CODE, biz.identity().code());
        if (amount.get().compareTo(limits.getOrDefault("maxAmount", new BigDecimal("30.00"))) > 0) {
            errors.add("amount.overLimit");
        }
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        int perBuyer = limits.getOrDefault("perBuyerPerMonth", BigDecimal.ONE).intValue();
        if (runs.countExecutedSince(CODE, target(in.buyerId()), utc(today.withDayOfMonth(1))) >= perBuyer) {
            errors.add("buyer.monthlyLimit");
        }
        BigDecimal dayCap = limits.getOrDefault("perDayAmount", new BigDecimal("300.00"));
        if (runs.sumExecutedAmountSince(CODE, utc(today)).add(amount.get()).compareTo(dayCap) > 0) {
            errors.add("amount.dailyLimit");
        }
        return new ValidationResult(errors);
    }

    @Override
    public DryRunResult dryRun(Input in) {
        BigDecimal amount =
                order(in.orderNo()).flatMap(o -> amount(o, in.items())).orElse(BigDecimal.ZERO);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("orderNo", in.orderNo());
        details.put("packageNo", in.packageNo());
        details.put("type", in.type());
        details.put("amount", amount.toPlainString());
        details.put("items", in.items().size());
        return new DryRunResult(
                target(in.buyerId()),
                in.type() + " " + in.orderNo() + " $" + amount.toPlainString(),
                details,
                amount,
                null);
    }

    @Override
    public Output execute(Input in, String idempotencyKey, long operatorId) {
        OrderDetailView o = order(in.orderNo())
                .orElseThrow(() -> new BizException(com.yuanyuan.agent.api.AgentError.AGT_ACTION_INVALID_INPUT));
        List<ItemApply> items = new ArrayList<>();
        for (Item it : in.items()) {
            LineView l = line(o, it.itemId()).orElseThrow();
            items.add(new ItemApply(
                    l.itemId(),
                    new Quantity(it.quantity()),
                    Money.of(lineAmount(l, it.quantity()), SiteContext.currency())));
        }
        String key = idempotencyKey.length() <= 64 ? idempotencyKey : idempotencyKey.substring(0, 64);
        AftersaleView a = aftersale.createOnBehalf(new PlatformAftersaleCommand(
                key,
                operatorId,
                in.orderNo(),
                AftersaleType.valueOf(in.type()),
                items,
                "NOT_RECEIVED",
                "AI logistics remedy: package " + (in.packageNo() == null ? "-" : in.packageNo()) + " reported lost",
                null,
                false));
        return new Output(in.orderNo(), a.aftersaleNo(), in.type());
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        return Optional.empty();
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        throw new UnsupportedOperationException("refunds and reshipments cannot be undone");
    }

    private Optional<OrderDetailView> order(String orderNo) {
        try {
            return Optional.ofNullable(orders.detail(orderNo));
        } catch (BizException e) {
            return Optional.empty();
        }
    }

    private static Optional<LineView> line(OrderDetailView o, Long itemId) {
        return o.lines() == null || itemId == null
                ? Optional.empty()
                : o.lines().stream().filter(l -> l.itemId() == itemId).findFirst();
    }

    /** 各行实付 × 件数 ÷ 行件数之和；任一行不属于订单或件数不合法为空。 */
    static Optional<BigDecimal> amount(OrderDetailView o, List<Item> items) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Item it : items) {
            Optional<LineView> l = line(o, it.itemId());
            if (l.isEmpty()
                    || it.quantity() == null
                    || it.quantity().signum() <= 0
                    || it.quantity().compareTo(l.get().quantity().value()) > 0) {
                return Optional.empty();
            }
            sum = sum.add(lineAmount(l.get(), it.quantity()));
        }
        return Optional.of(sum);
    }

    static BigDecimal lineAmount(LineView l, BigDecimal qty) {
        return l.payAmount().amount().multiply(qty).divide(l.quantity().value(), 2, RoundingMode.HALF_UP);
    }

    static String target(Long buyerId) {
        return "buyer:" + buyerId;
    }

    private static LocalDateTime utc(LocalDate day) {
        return day.atStartOfDay(ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
