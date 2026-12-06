package com.yuanyuan.channel.tax.application;

import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.tax.TaxCalculation;
import com.yuanyuan.spi.tax.TaxCalculationLine;
import com.yuanyuan.spi.tax.TaxCalculationRequest;
import com.yuanyuan.spi.tax.TaxEngineProvider;
import com.yuanyuan.spi.tax.TaxReasons;
import com.yuanyuan.spi.tax.TaxReversalLine;
import com.yuanyuan.spi.tax.TaxReversalRequest;
import com.yuanyuan.spi.tax.TaxTransaction;
import com.yuanyuan.spi.tax.TransactionPort;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * 税务引擎的平台侧适配（平台 SPI 计划 M4）：经 {@link SpiInvoker} 调用税务接入包（契约 {@link TaxEngineProvider}），负责平台 DTO 与契约模型互转、
 * 把 {@link SpiException} 翻译成 {@link TaxEngineException}。
 *
 * <ul>
 *   <li>业务身份：门面不带身份（M4-1 方案 A），一律用站点身份 {@code shop.biz.site-identity}（启动时写入 {@code SiteIdentity}，美国站 {@code vsmall.2c}），
 *       按身份链上 {@code capabilities.tax.providers} 的绑定选提供方（一期绑在根身份 {@code 2c}：{@code stripe-tax}）；提交以子单号、冲回以冲回单号作单据号
 *   <li>熔断由契约方法上的 {@code @SpiOperation} 决定（calculate、createFromCalculation、reverse 经过，熔断名 {@code stripe-tax}，与迁移前一致）
 *   <li>应税金额在这里扣优惠（{@code amount − discount}，不为负），接入包只收应税金额
 * </ul>
 */
public final class SpiTaxEngine implements TaxEngine {

    private static final Class<TaxEngineProvider> CONTRACT = TaxEngineProvider.class;

    private final SpiInvoker invoker;
    private final String siteIdentity;

    public SpiTaxEngine(SpiInvoker invoker, String siteIdentity) {
        this.invoker = invoker;
        this.siteIdentity = siteIdentity;
    }

    @Override
    public GroupTax calculate(TaxRequest request, TaxGroup group) {
        TaxCalculation c = call(
                BizContext.of(siteIdentity), (p, ctx) -> p.calculations().calculate(ctx, toContract(request, group)));
        return new GroupTax(
                group.groupKey(), c.calculationId(), c.lineTax(), c.shippingTax(), Map.of(), false, c.expiresAt());
    }

    @Override
    public Transaction createTransaction(String calculationId, String reference) {
        TaxTransaction t = call(
                document(reference),
                (p, ctx) -> transactions(p)
                        .createFromCalculation(ctx, calculationId, reference, "commit-" + calculationId));
        return new Transaction(
                t.transactionId(),
                t.lines().stream()
                        .map(l -> new TransactionLine(l.lineRef(), l.providerLineId(), l.amount(), l.taxAmount()))
                        .toList(),
                t.shippingAmount(),
                t.shippingTax());
    }

    @Override
    public String createReversal(
            String originalTransaction,
            String reference,
            boolean full,
            List<ReversalLine> lines,
            Money shippingAmount,
            Money shippingTax) {
        TaxReversalRequest request = new TaxReversalRequest(
                originalTransaction,
                reference,
                reversalKey(reference, originalTransaction),
                full,
                lines.stream()
                        .map(l -> new TaxReversalLine(l.originalLineItem(), l.reference(), l.amount(), l.amountTax()))
                        .toList(),
                shippingAmount,
                shippingTax);
        return call(document(reference), (p, ctx) -> transactions(p).reverse(ctx, request))
                .reversalId();
    }

    /**
     * 冲回的幂等键带上被冲回的交易：同一冲回单改冲另一笔交易（如改地址重新提交后，之前冲原交易被拒的退款冲回改冲新交易）时
     * 参数不同，旧键在 Stripe 保留至少 24 小时、会报 idempotency_error；带上交易号后换交易即换键，对同一交易重试仍是同一个键。
     */
    static String reversalKey(String reference, String originalTransaction) {
        return "reverse-" + reference + "-" + originalTransaction;
    }

    private BizContext document(String documentNo) {
        return new BizContext(BizIdentity.of(siteIdentity), Set.of(), documentNo, null);
    }

    private static TransactionPort transactions(TaxEngineProvider p) {
        return p.transactions().orElseThrow(() -> SpiException.unsupported("transactions"));
    }

    private <R> R call(BizContext biz, BiFunction<TaxEngineProvider, CallContext, R> fn) {
        try {
            return invoker.provider(CONTRACT, biz).call(fn);
        } catch (SpiException e) {
            throw translate(e);
        }
    }

    /**
     * 分类对应（与迁移前 {@code StripeApiException} 的状态位逐项对应）：
     *
     * <ul>
     *   <li>运行时没发出（熔断打开、并发上限）→ 不可用、故障（{@code circuit_open}）
     *   <li>RETRYABLE、UNKNOWN_OUTCOME、RATE_LIMITED、AUTH_FAILED、QUOTA_EXHAUSTED、ACCOUNT_SUSPENDED → 不可用、故障
     *   <li>UNSUPPORTED（身份没有绑定、包被停用或加载失败）→ 不可用、故障（计价按备用税率，冷却期内不再试）
     *   <li>INVALID_REQUEST（{@code inconsistent_response}）→ 不可用、不是故障
     *   <li>BUSINESS_REJECTED（ADDRESS_INVALID）→ 地址无效
     *   <li>其余 INVALID_REQUEST、BUSINESS_REJECTED → 请求被拒
     * </ul>
     */
    static TaxEngineException translate(SpiException e) {
        String message =
                "tax engine " + e.kind() + e.reasonCode().map(r -> "/" + r).orElse("");
        if (e.notSent()) {
            return new TaxEngineException(
                    TaxEngineException.Kind.UNAVAILABLE, true, TaxEngineException.CIRCUIT_OPEN, message, e);
        }
        String kind = e.kind().name().toLowerCase(Locale.ROOT);
        return switch (e.kind()) {
            case RETRYABLE,
                    UNKNOWN_OUTCOME,
                    RATE_LIMITED,
                    AUTH_FAILED,
                    QUOTA_EXHAUSTED,
                    ACCOUNT_SUSPENDED,
                    UNSUPPORTED -> new TaxEngineException(TaxEngineException.Kind.UNAVAILABLE, true, kind, message, e);
            case INVALID_REQUEST ->
                e.reasonCode()
                        .filter(TaxReasons.INCONSISTENT_RESPONSE::equals)
                        .map(r -> new TaxEngineException(
                                TaxEngineException.Kind.UNAVAILABLE,
                                false,
                                TaxEngineException.INCONSISTENT,
                                message,
                                e))
                        .orElseGet(() -> new TaxEngineException(
                                TaxEngineException.Kind.REJECTED,
                                false,
                                e.reasonCode().orElse(kind),
                                message,
                                e));
            case BUSINESS_REJECTED ->
                e.reasonCode()
                        .filter(TaxReasons.ADDRESS_INVALID::equals)
                        .map(r -> new TaxEngineException(TaxEngineException.Kind.ADDRESS_INVALID, false, r, message, e))
                        .orElseGet(() -> new TaxEngineException(
                                TaxEngineException.Kind.REJECTED,
                                false,
                                e.reasonCode().orElse(kind),
                                message,
                                e));
        };
    }

    static TaxCalculationRequest toContract(TaxRequest request, TaxGroup group) {
        return new TaxCalculationRequest(
                group.groupKey(),
                request.currency(),
                address(request.shipTo()),
                group.shipFrom() == null ? null : address(group.shipFrom()),
                group.lines().stream().map(SpiTaxEngine::line).toList(),
                group.freightAmount());
    }

    private static TaxCalculationLine line(TaxLine l) {
        Money net = l.discount() == null ? l.amount() : l.amount().minus(l.discount());
        return new TaxCalculationLine(
                l.lineRef(), l.quantity(), net.isNegative() ? Money.zero(SiteContext.currency()) : net, l.taxCode());
    }

    private static Address address(TaxAddress a) {
        return new Address(a.line1(), a.line2(), a.city(), a.state(), a.zip(), a.country());
    }
}
