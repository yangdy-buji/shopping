package com.yuanyuan.agent.application.actions;

import com.yuanyuan.agent.api.ActionPolicyAdminApi;
import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.agent.infrastructure.ActionRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceSellerApi.ChangePriceCommand;
import com.yuanyuan.product.api.PriceSellerApi.PriceChangeResult;
import com.yuanyuan.product.api.PriceSellerApi.PriceItem;
import com.yuanyuan.product.api.PriceSellerApi.PriceItemResult;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.spi.BizContext;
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
import org.springframework.stereotype.Component;

/**
 * {@code pricing.follow-cost} 成本变动后跟价（平台 SPI 计划 AI1 第二批；AI 自动化页「定价与营销 → 成本变动后的跟价」）：经商品模块
 * {@link PriceSellerApi#changePrices}（{@code ChangeSource.AGENT}，与后台改价同一套价格护栏）改标准售价。新价由代码按「保持原加价倍数」算出
 * （触发器 {@code CostChangeTrigger}），不经 AI。
 *
 * <ul>
 *   <li>输入：offerId、currentPrice（准备时的标准售价）、newPrice、oldCost / newCost（单件成本，来自 {@code SupplierCostChanged}）；
 *   <li>校验（提交与批准时各一次）：当前标准售价仍等于 currentPrice（否则 {@code price.changed}，不覆盖别人的改价）；幅度不超过生效限额
 *       {@code maxPctPerChange}（缺省 5%，{@code pct.overLimit}）；降价后毛利率不低于 sys_config {@code selection.margin.floor}（缺省 0.30，
 *       {@code margin.belowFloor}；涨价总是改善毛利，不挡）；同一 offer 当天已跟过价（{@code perOfferPerDay}，缺省 1，{@code offer.dailyLimit}）。
 *       L1 时网关不计数，后两项在这里按生效限额自查；
 *   <li>执行：APPLIED 即生效；NEED_CONFIRM（护栏要求二次确认）由批准即确认（{@code confirmChanges}）；PENDING_APPROVAL（低于成本等）照常进价格审批，
 *       输出 {@code pendingApproval = true}、不给回滚句柄；REJECTED（低于最低价等拦截项）抛 {@code AGT_ACTION_INVALID_INPUT}；
 *   <li>回滚：改回原价（同样经价格护栏）；当前价已不是本动作改成的即 {@code AGT_ROLLBACK_CONFLICT}。
 * </ul>
 */
@Component
class PricingFollowCostAction implements AgentAction<PricingFollowCostAction.Input, PricingFollowCostAction.Output> {

    static final String CODE = "pricing.follow-cost";
    static final long SELLER = 1L;
    static final BigDecimal DEFAULT_MAX_PCT = new BigDecimal("0.05");
    static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Los_Angeles");

    record Input(Long offerId, BigDecimal currentPrice, BigDecimal newPrice, BigDecimal oldCost, BigDecimal newCost) {}

    record Output(long offerId, String oldPrice, String newPrice, String status, boolean pendingApproval) {}

    private final PriceSellerApi prices;
    // 延迟取：策略服务经 ActionSupport 依赖 ActionCatalog（收集本动作），直接注入成环
    private final org.springframework.beans.factory.ObjectProvider<ActionPolicyAdminApi> policies;
    private final ActionRepository runs;
    private final SysConfig config;
    private final Clock clock;

    PricingFollowCostAction(
            PriceSellerApi prices,
            org.springframework.beans.factory.ObjectProvider<ActionPolicyAdminApi> policies,
            ActionRepository runs,
            SysConfig config,
            Clock clock) {
        this.prices = prices;
        this.policies = policies;
        this.runs = runs;
        this.config = config;
        this.clock = clock;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "成本变动后跟价";
    }

    @Override
    public Class<Input> inputType() {
        return Input.class;
    }

    @Override
    public LimitSpec limits() {
        Map<String, LimitKind> keys = new LinkedHashMap<>();
        keys.put("maxPctPerChange", LimitKind.MAGNITUDE_MAX);
        keys.put("perOfferPerDay", LimitKind.COUNT_PER_TARGET_PER_DAY);
        keys.put("perDay", LimitKind.COUNT_PER_DAY);
        return new LimitSpec(keys);
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(false, false, true, false);
    }

    @Override
    public ValidationResult validate(Input in, BizContext biz) {
        if (in.offerId() == null
                || positive(in.currentPrice()) == null
                || positive(in.newPrice()) == null
                || positive(in.newCost()) == null) {
            return ValidationResult.fail("input.incomplete");
        }
        Optional<BigDecimal> current = currentPrice(in.offerId());
        if (current.isEmpty()) {
            return ValidationResult.fail("price.notFound");
        }
        List<String> errors = new ArrayList<>();
        if (current.get().compareTo(in.currentPrice()) != 0) {
            errors.add("price.changed");
        }
        if (in.newPrice().compareTo(in.currentPrice()) == 0) {
            errors.add("price.unchanged");
        }
        Map<String, BigDecimal> limits =
                policies.getObject().effectiveLimits(CODE, biz.identity().code());
        BigDecimal maxPct = limits.getOrDefault("maxPctPerChange", DEFAULT_MAX_PCT);
        if (pct(in).abs().compareTo(maxPct) > 0) {
            errors.add("pct.overLimit");
        }
        if (in.newPrice().compareTo(in.currentPrice()) < 0) {
            BigDecimal floor = new BigDecimal(config.getString("selection.margin.floor", "0.30"));
            BigDecimal margin = in.newPrice().subtract(in.newCost()).divide(in.newPrice(), 4, RoundingMode.HALF_UP);
            if (margin.compareTo(floor) < 0) {
                errors.add("margin.belowFloor");
            }
        }
        int perOffer = limits.getOrDefault("perOfferPerDay", BigDecimal.ONE).intValue();
        if (runs.countExecutedSince(CODE, target(in.offerId()), dayStartUtc()) >= perOffer) {
            errors.add("offer.dailyLimit");
        }
        return new ValidationResult(errors);
    }

    @Override
    public DryRunResult dryRun(Input in) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("offerId", in.offerId());
        details.put("oldPrice", plain(in.currentPrice()));
        details.put("newPrice", plain(in.newPrice()));
        details.put("oldCost", plain(in.oldCost()));
        details.put("newCost", plain(in.newCost()));
        details.put(
                "changePct",
                pct(in).multiply(BigDecimal.valueOf(100))
                        .setScale(2, RoundingMode.HALF_UP)
                        .toPlainString());
        return new DryRunResult(
                target(in.offerId()),
                "$" + plain(in.currentPrice()) + " → $" + plain(in.newPrice()),
                details,
                null,
                pct(in));
    }

    @Override
    public Output execute(Input in, String idempotencyKey, long operatorId) {
        PriceItemResult r = change(in.offerId(), in.newPrice(), idempotencyKey, "AI follow cost", operatorId);
        return new Output(
                in.offerId(),
                plain(in.currentPrice()),
                plain(in.newPrice()),
                r.status().name(),
                r.status() == ChangeRequestStatus.PENDING_APPROVAL);
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        if (out.pendingApproval()) {
            return Optional.empty();
        }
        Map<String, String> data = new LinkedHashMap<>();
        data.put("offerId", String.valueOf(out.offerId()));
        data.put("oldPrice", out.oldPrice());
        data.put("newPrice", out.newPrice());
        return Optional.of(new RollbackHandle(data));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        long offerId = Long.parseLong(handle.get("offerId"));
        BigDecimal now = currentPrice(offerId).orElseThrow(() -> new BizException(AgentError.AGT_ROLLBACK_CONFLICT));
        if (now.compareTo(new BigDecimal(handle.get("newPrice"))) != 0) {
            throw new BizException(AgentError.AGT_ROLLBACK_CONFLICT);
        }
        change(offerId, new BigDecimal(handle.get("oldPrice")), idempotencyKey, "AI follow cost rollback", operatorId);
    }

    private PriceItemResult change(long offerId, BigDecimal amount, String requestId, String reason, long operatorId) {
        String key = requestId.length() <= 64 ? requestId : requestId.substring(0, 64);
        PriceChangeResult result = prices.changePrices(
                SELLER,
                new ChangePriceCommand(
                        key,
                        ChangeSource.AGENT,
                        reason,
                        List.of(new PriceItem(
                                offerId, PriceType.REGULAR, Money.of(amount, SiteContext.currency()), null, null)),
                        operatorId));
        PriceItemResult r = result.items().getFirst();
        if (r.status() == ChangeRequestStatus.NEED_CONFIRM) {
            r = prices.confirmChanges(SELLER, key, operatorId).items().stream()
                    .filter(x -> x.offerId() == offerId)
                    .findFirst()
                    .orElse(r);
        }
        if (r.status() == ChangeRequestStatus.REJECTED || r.status() == ChangeRequestStatus.CANCELED) {
            throw new BizException(
                    AgentError.AGT_ACTION_INVALID_INPUT,
                    AgentError.AGT_ACTION_INVALID_INPUT.defaultMessage(),
                    Map.of("errors", "price.guardrailBlocked"));
        }
        return r;
    }

    /** 当前生效的标准售价（REGULAR、ACTIVE）。 */
    Optional<BigDecimal> currentPrice(long offerId) {
        try {
            return prices.getOfferPrices(SELLER, offerId).lines().stream()
                    .filter(l -> l.type() == PriceType.REGULAR && "ACTIVE".equals(l.status()))
                    .map(l -> l.amount().amount())
                    .findFirst();
        } catch (BizException e) {
            return Optional.empty();
        }
    }

    private LocalDateTime dayStartUtc() {
        LocalDate day = LocalDate.now(clock.withZone(BUSINESS_ZONE));
        return day.atStartOfDay(BUSINESS_ZONE)
                .withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
    }

    static String target(long offerId) {
        return "offer:" + offerId;
    }

    static BigDecimal pct(Input in) {
        return in.newPrice().subtract(in.currentPrice()).divide(in.currentPrice(), 4, RoundingMode.HALF_UP);
    }

    private static BigDecimal positive(BigDecimal v) {
        return v == null || v.signum() <= 0 ? null : v;
    }

    private static String plain(BigDecimal v) {
        return v == null ? "" : v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
