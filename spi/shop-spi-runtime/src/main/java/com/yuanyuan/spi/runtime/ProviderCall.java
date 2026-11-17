package com.yuanyuan.spi.runtime;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiException;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 一次提供方调用（{@link SpiInvoker#provider}）。不可变：{@link #byCode}、{@link #connection} 返回新对象。
 *
 * <pre>{@code
 * // 按业务身份上的绑定选（沿身份树继承）
 * spi.provider(PaymentProvider.class, biz).call((p, ctx) -> p.payments().create(ctx, cmd));
 * // 已有单据：按单据上记录的提供方与连接定向
 * spi.provider(PaymentProvider.class, biz).byCode(order.providerCode()).connection(order.connectionId())
 *    .call((p, ctx) -> p.refunds().refund(ctx, cmd));
 * // 多个提供方按优先级依次尝试
 * spi.provider(SupplierProvider.class, biz).firstAccepted((p, ctx) -> p.orders().orElseThrow().submit(ctx, po));
 * }</pre>
 *
 * 回调拿到的 {@code p} 是运行时的代理：每个契约方法（含端口上的方法）的调用都单独经过超时、并发上限、熔断（按方法上的
 * {@code @SpiOperation}）、类加载器切换与指标；端口取值方法（无参、返回契约里的接口或其 Optional）直接返回端口的代理。
 * 回调只会执行一次，可以在回调里组装请求。失败一律是 {@link SpiException}（分类见 {@link SpiExceptions}）。
 */
public final class ProviderCall<P extends CapabilityProvider> {

    private final SpiInvoker invoker;
    private final Class<P> contract;
    private final BizContext biz;
    private final String code;
    private final String connectionId;

    ProviderCall(SpiInvoker invoker, Class<P> contract, BizContext biz, String code, String connectionId) {
        this.invoker = invoker;
        this.contract = contract;
        this.biz = biz;
        this.code = code;
        this.connectionId = connectionId;
    }

    /** 按 code 定向，不看业务身份上的绑定（退款回到当初收款的那一家）。 */
    public ProviderCall<P> byCode(String providerCode) {
        return new ProviderCall<>(invoker, contract, biz, providerCode, connectionId);
    }

    /** 用指定连接（单据上记录的连接 id），不按业务身份重新选。 */
    public ProviderCall<P> connection(String id) {
        return new ProviderCall<>(invoker, contract, biz, code, id);
    }

    /** 调用并返回结果。 */
    public <R> R call(BiFunction<P, CallContext, R> callback) {
        return execute(callback).value();
    }

    /** 不需要 {@link CallContext} 的调用（如 {@code descriptor()}）。 */
    public <R> R call(Function<P, R> callback) {
        return execute((p, ctx) -> callback.apply(p)).value();
    }

    /** 调用并返回结果与选中的提供方、连接（用于落单）。 */
    public <R> ProviderResult<R> execute(BiFunction<P, CallContext, R> callback) {
        String selected = code != null ? code : invoker.primaryCode(contract, biz);
        return invoker.invoke(contract, biz, selected, connectionId, callback);
    }

    /**
     * 按业务身份绑定的顺序依次尝试，返回第一个成功的结果。请求没发出、被拒绝、不支持、限流、额度耗尽、鉴权或账号问题时换下一个；
     * 结果未知（{@code UNKNOWN_OUTCOME}，可能已经下单）时立即抛出，不再尝试别家。都失败时抛最后一个错误。
     */
    public <R> ProviderResult<R> firstAccepted(BiFunction<P, CallContext, R> callback) {
        List<String> codes = code != null ? List.of(code) : invoker.boundCodes(contract, biz);
        if (codes.isEmpty()) {
            throw new SpiException(
                    SpiException.Kind.UNSUPPORTED,
                    "no provider bound for " + SpiInvoker.capabilityOf(contract) + " along the identity chain of "
                            + biz.identity().code());
        }
        SpiException last = null;
        for (String c : codes) {
            try {
                return invoker.invoke(contract, biz, c, connectionId, callback);
            } catch (SpiException e) {
                if (e.kind() == SpiException.Kind.UNKNOWN_OUTCOME) {
                    throw e;
                }
                last = e;
            }
        }
        throw last;
    }
}
