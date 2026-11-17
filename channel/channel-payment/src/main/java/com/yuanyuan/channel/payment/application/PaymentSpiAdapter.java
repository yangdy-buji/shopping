package com.yuanyuan.channel.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderView;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.EventPage;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.runtime.SpiInvoker;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 支付渠道的新实现（平台 SPI 计划 M5）：实现模块内的 {@link PaymentProvider}，一个 code 一个实例，经 {@link SpiInvoker} 调用支付接入包
 * （{@link com.yuanyuan.spi.payment.PaymentProvider}），负责标准模型与平台 DTO 互转、把 {@link SpiException} 翻译回现有错误码、在平台侧打原来在
 * 旧实现里打的指标。
 *
 * <ul>
 *   <li>业务身份：门面签名不带身份，一律用站点身份（{@code shop.biz.site-identity}，缺省 {@code vsmall.2c}）；连接由运行时按身份配置选
 *   <li>连接凭证不齐（等同旧实现 {@code ready()} 为假）：在进入受防护的操作之前判掉，直接抛 CHANNEL_PAYMENT_UNAVAILABLE，不计入熔断
 *   <li>经不经熔断由契约方法上的 {@code @SpiOperation} 决定（与旧熔断包装逐项一致）；熔断名 {@code stripe} / {@code paypal}
 * </ul>
 */
final class PaymentSpiAdapter implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(PaymentSpiAdapter.class);

    private static final Class<com.yuanyuan.spi.payment.PaymentProvider> CONTRACT =
            com.yuanyuan.spi.payment.PaymentProvider.class;

    private final String code;
    private final SpiInvoker invoker;
    private final PaymentConnectionResolver connections;
    private final PaymentErrorTranslator errors;
    private final MeterRegistry meters;

    PaymentSpiAdapter(
            String code,
            SpiInvoker invoker,
            PaymentConnectionResolver connections,
            PaymentErrorTranslator errors,
            MeterRegistry meters) {
        this.code = code;
        this.invoker = invoker;
        this.connections = connections;
        this.errors = errors;
        this.meters = meters;
    }

    @Override
    public String code() {
        return code;
    }

    /** 渠道未就绪（连接凭证不齐）：调用前判掉，不经熔断。 */
    private static final class NotReady extends RuntimeException {
        NotReady() {
            super("payment connection not ready", null, false, false);
        }
    }

    /** 经运行时调用：先看连接是否就绪，再执行；异常翻译成现有错误码。 */
    private <R> R call(String connectionId, BiFunction<com.yuanyuan.spi.payment.PaymentProvider, CallContext, R> fn) {
        BizContext biz = connections.site();
        try {
            var call = invoker.provider(CONTRACT, biz).byCode(code);
            if (connectionId != null) {
                call = call.connection(connectionId);
            }
            return call.call((p, ctx) -> {
                if (!p.health(ctx).isUp()) {
                    throw new NotReady();
                }
                return fn.apply(p, ctx);
            });
        } catch (NotReady e) {
            log.error("{} payment connection is not configured (credentials missing)", code);
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
        } catch (SpiException e) {
            throw errors.translate(code, e);
        }
    }

    private <R> R call(BiFunction<com.yuanyuan.spi.payment.PaymentProvider, CallContext, R> fn) {
        return call(null, fn);
    }

    private static <T> T port(Optional<T> port, String name) {
        return port.orElseThrow(() -> SpiException.unsupported(name));
    }

    private static PaymentsPort payments(com.yuanyuan.spi.payment.PaymentProvider p) {
        return port(p.payments(), "payments");
    }

    private static RefundsPort refunds(com.yuanyuan.spi.payment.PaymentProvider p) {
        return port(p.refunds(), "refunds");
    }

    private static DisputesPort disputes(com.yuanyuan.spi.payment.PaymentProvider p) {
        return port(p.disputes(), "disputes");
    }

    private static ReconciliationPort reconciliation(com.yuanyuan.spi.payment.PaymentProvider p) {
        return port(p.reconciliation(), "reconciliation");
    }

    private static WalletPort wallet(com.yuanyuan.spi.payment.PaymentProvider p) {
        return port(p.wallet(), "wallet");
    }

    // ---------------------------------------------------------------- 就绪与熔断

    /** 身份允许该提供方、包已加载、连接凭证齐全（不访问外部系统）。 */
    @Override
    public boolean ready() {
        if (!connections.allowed(code)) {
            return false;
        }
        try {
            return invoker.provider(CONTRACT, connections.site())
                    .byCode(code)
                    .call((p, ctx) -> p.health(ctx).isUp());
        } catch (SpiException e) {
            return false;
        }
    }

    /** 运行时该提供方默认熔断的只读状态（不占半开名额）。 */
    @Override
    public boolean accepting() {
        return invoker.isAccepting(CONTRACT, code, connections.connectionFor(code));
    }

    @Override
    public Map<String, String> clientConfig() {
        return call((p, ctx) -> p.clientConfig(ctx));
    }

    // ---------------------------------------------------------------- 收款

    @Override
    public ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd) {
        return PaymentSpiMappings.payment(call((p, ctx) -> payments(p).create(ctx, PaymentSpiMappings.create(cmd))));
    }

    @Override
    public PaymentMethodPreview inspect(String confirmationToken) {
        return PaymentSpiMappings.preview(call((p, ctx) -> payments(p).inspect(ctx, confirmationToken)));
    }

    @Override
    public ChannelPaymentResult confirm(ChannelConfirmCommand cmd) {
        return PaymentSpiMappings.payment(call((p, ctx) -> payments(p).confirm(ctx, PaymentSpiMappings.confirm(cmd))));
    }

    @Override
    public ChannelPaymentQueryResult queryPayment(String channelPaymentId) {
        return PaymentSpiMappings.query(call((p, ctx) -> payments(p).query(ctx, channelPaymentId)));
    }

    @Override
    public void cancelPayment(String channelPaymentId) {
        call((p, ctx) -> {
            payments(p).cancel(ctx, channelPaymentId);
            return null;
        });
    }

    // ---------------------------------------------------------------- 退款

    @Override
    public ChannelRefundResult refund(ChannelRefundCommand cmd) {
        return PaymentSpiMappings.refundResult(
                call((p, ctx) -> refunds(p).refund(ctx, PaymentSpiMappings.refund(cmd))));
    }

    @Override
    public ChannelRefundResult queryRefund(String channelRefundId) {
        return PaymentSpiMappings.refundResult(call((p, ctx) -> refunds(p).query(ctx, channelRefundId)));
    }

    // ---------------------------------------------------------------- 对账

    /** 补拉；包把超过翻页上限的截断标在 {@link EventPage#truncated()} 上，这里打点（原来在旧实现里打）。 */
    @Override
    public List<ChannelEventView> listEvents(Instant since) {
        EventPage page = call((p, ctx) -> reconciliation(p).listEvents(ctx, since));
        if (page.truncated()) {
            log.error(
                    "{} event backfill truncated ({} events): the oldest events since {} were not fetched",
                    code,
                    page.events().size(),
                    since);
            if (meters != null) {
                meters.counter("shop_payment_event_backfill_truncated", "provider", code)
                        .increment();
            }
        }
        return page.events().stream()
                .map(e -> PaymentSpiMappings.event(code, e))
                .toList();
    }

    @Override
    public SettlementBatchView fetchSettlement(LocalDate day) {
        return PaymentSpiMappings.settlement(
                code, call((p, ctx) -> reconciliation(p).fetchSettlement(ctx, day)));
    }

    // ---------------------------------------------------------------- 拒付

    @Override
    public DisputeQueryResult queryDispute(String channelDisputeId) {
        return PaymentSpiMappings.dispute(call((p, ctx) -> disputes(p).query(ctx, channelDisputeId)));
    }

    @Override
    public DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd) {
        return PaymentSpiMappings.dispute(
                call((p, ctx) -> disputes(p).submitEvidence(ctx, PaymentSpiMappings.evidence(cmd))));
    }

    @Override
    public DisputeQueryResult acceptDispute(String channelDisputeId) {
        return PaymentSpiMappings.dispute(call((p, ctx) -> disputes(p).accept(ctx, channelDisputeId)));
    }

    // ---------------------------------------------------------------- 钱包

    @Override
    public String ensureCustomer(String payerRef) {
        return call((p, ctx) -> wallet(p).ensureCustomer(ctx, payerRef));
    }

    @Override
    public void detachPaymentMethod(String channelPaymentMethodId) {
        call((p, ctx) -> {
            wallet(p).detachPaymentMethod(ctx, channelPaymentMethodId);
            return null;
        });
    }

    @Override
    public WalletOrderView createWalletOrder(WalletOrderCommand cmd) {
        return PaymentSpiMappings.walletOrder(
                code, call((p, ctx) -> wallet(p).createWalletOrder(ctx, PaymentSpiMappings.walletOrder(cmd))));
    }

    @Override
    public WalletOrderView queryWalletOrder(String channelOrderId) {
        return PaymentSpiMappings.walletOrder(code, call((p, ctx) -> wallet(p).queryWalletOrder(ctx, channelOrderId)));
    }

    // ---------------------------------------------------------------- webhook

    @Override
    public ParsedWebhook parseWebhook(Map<String, String> headers, byte[] body) {
        return parseWebhook(null, headers, body);
    }

    /** 按连接验签（新路径 {@code /webhooks/payment/{code}/{connectionId}}）；旧路径用默认连接。webhook 不看就绪（密钥为空由包拒绝）。 */
    @Override
    public ParsedWebhook parseWebhook(String connectionId, Map<String, String> headers, byte[] body) {
        try {
            var call = invoker.provider(CONTRACT, connections.site()).byCode(code);
            if (connectionId != null) {
                call = call.connection(connectionId);
            }
            return PaymentSpiMappings.webhook(
                    code, call.call((p, ctx) -> p.webhooks().parse(ctx, new WebhookRequest(headers, body))));
        } catch (SpiException e) {
            if (e.kind() == SpiException.Kind.INVALID_REQUEST && e.reasonCode().isEmpty()) {
                // 连接不存在或不属于该提供方：按验签失败拒绝（web-hook 回 400），不暴露连接是否存在
                throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
            }
            throw errors.translate(code, e);
        }
    }

    /** 测试用：同一个调用路径拿到上下文里选中的连接 id。 */
    String connectionUsed() {
        return call((p, ctx) -> ctx.connection().connectionId());
    }
}
