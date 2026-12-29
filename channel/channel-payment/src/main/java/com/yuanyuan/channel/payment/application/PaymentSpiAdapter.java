package com.yuanyuan.channel.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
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
import com.yuanyuan.channel.payment.application.PaymentConnectionBindings.Type;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.EventPage;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.PayoutAccount;
import com.yuanyuan.spi.payment.PayoutAccountRequest;
import com.yuanyuan.spi.payment.PayoutResult;
import com.yuanyuan.spi.payment.PayoutReversalRequest;
import com.yuanyuan.spi.payment.PayoutTransferRequest;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.SellerPayoutPort;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.SettlementLine;
import com.yuanyuan.spi.payment.ShippingInfoResult;
import com.yuanyuan.spi.payment.WalletOrder;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.runtime.ProviderResult;
import com.yuanyuan.spi.runtime.SpiInvoker;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
 *   <li>业务身份：渠道命令不带身份（A7 的守护只允许带 bizCode 的 api record 有规范构造器，加组件就得改现有调用与测试），一律用站点身份
 *       （{@code shop.biz.site-identity}，美国站 {@code vsmall.2c}）；一期所有身份都继承它的支付配置，结果相同
 *   <li>连接（步骤 5）：新建支付、钱包订单、Customer 按身份配置选连接（运行时），结果回来写 {@link PaymentConnectionBindings} 并在结果里带回；
 *       之后签名不带连接的调用按 (provider, 对象类型, 对象 id) 找回连接——退款、拒付回到原收款连接，不按当前身份配置重新路由；
 *       找不到（迁移前由旧实现建的对象）用默认连接 {@code shop.biz.default-connections.payment.<code>}
 *   <li>对账与补拉：遍历该提供方已配置的连接逐个调用再合并（M5-3，一期每个提供方一个连接）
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
    private final PaymentConnectionBindings bindings;
    private final MeterRegistry meters;

    PaymentSpiAdapter(
            String code,
            SpiInvoker invoker,
            PaymentConnectionResolver connections,
            PaymentErrorTranslator errors,
            PaymentConnectionBindings bindings,
            MeterRegistry meters) {
        this.code = code;
        this.invoker = invoker;
        this.connections = connections;
        this.errors = errors;
        this.bindings = bindings;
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

    /**
     * 经运行时调用：先看连接是否就绪，再执行；异常翻译成现有错误码。
     *
     * @param bizCode 业务身份，空为站点身份
     * @param connectionId 指定连接（单据上的连接）；{@code null} 时按身份配置选
     */
    private <R> ProviderResult<R> exec(
            String bizCode,
            String connectionId,
            BiFunction<com.yuanyuan.spi.payment.PaymentProvider, CallContext, R> fn) {
        BizContext biz = connections.biz(bizCode);
        try {
            var call = invoker.provider(CONTRACT, biz).byCode(code);
            if (connectionId != null) {
                call = call.connection(connectionId);
            }
            return call.execute((p, ctx) -> {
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

    private <R> R call(String connectionId, BiFunction<com.yuanyuan.spi.payment.PaymentProvider, CallContext, R> fn) {
        return exec(null, connectionId, fn).value();
    }

    private <R> R call(BiFunction<com.yuanyuan.spi.payment.PaymentProvider, CallContext, R> fn) {
        return call(null, fn);
    }

    /** 已有对象的连接：绑定表，没有时默认连接（不按当前身份配置重新路由）。 */
    private String existing(Type type, String objectId) {
        String c = bindings.find(code, type, objectId);
        return c != null ? c : connections.defaultConnection(code);
    }

    private void bind(Type type, String objectId, String connectionId, String bizCode) {
        bindings.bind(code, type, objectId, connectionId, bizCode);
    }

    /** 渠道对象所属的连接（payment 写单据的 connection_id 副本用）。 */
    String connectionOf(String objectType, String objectId) {
        return existing(Type.valueOf(objectType), objectId);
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

    /** 运行时该提供方（站点身份的收款连接）熔断的只读状态（不占半开名额）。 */
    @Override
    public boolean accepting() {
        return invoker.isAccepting(CONTRACT, code, connections.connectionFor(code));
    }

    @Override
    public Map<String, String> clientConfig() {
        return call((p, ctx) -> p.clientConfig(ctx));
    }

    // ---------------------------------------------------------------- 收款

    /** 新建支付：按身份选连接，渠道支付号绑定到该连接，连接 id 随结果返回（payment 写进 pay_transaction.connection_id）。 */
    @Override
    public ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd) {
        ProviderResult<PaymentOutcome> r =
                exec(null, null, (p, ctx) -> payments(p).create(ctx, PaymentSpiMappings.create(cmd)));
        bind(Type.PAYMENT, r.value().channelPaymentId(), r.connectionId(), null);
        return PaymentSpiMappings.payment(r.value(), r.connectionId());
    }

    /** 预览：PayPal 的令牌是已建的订单（按绑定）；Stripe 的确认令牌由前端按站点账号生成（按身份选）。 */
    @Override
    public PaymentMethodPreview inspect(String confirmationToken) {
        String bound = bindings.find(code, Type.WALLET_ORDER, confirmationToken);
        return PaymentSpiMappings.preview(call(bound, (p, ctx) -> payments(p).inspect(ctx, confirmationToken)));
    }

    @Override
    public ChannelPaymentResult confirm(ChannelConfirmCommand cmd) {
        String connection = existing(Type.PAYMENT, cmd.channelPaymentId());
        ProviderResult<PaymentOutcome> r =
                exec(null, connection, (p, ctx) -> payments(p).confirm(ctx, PaymentSpiMappings.confirm(cmd)));
        return PaymentSpiMappings.payment(r.value(), r.connectionId());
    }

    /** 查询；渠道扣款号（Stripe charge、PayPal capture）第一次出现时绑定到同一连接（退款按扣款号找回）。 */
    @Override
    public ChannelPaymentQueryResult queryPayment(String channelPaymentId) {
        String connection = existing(Type.PAYMENT, channelPaymentId);
        ChannelPaymentQueryResult q = PaymentSpiMappings.query(
                call(connection, (p, ctx) -> payments(p).query(ctx, channelPaymentId)));
        bind(Type.CHARGE, q.channelChargeId(), connection, null);
        return q;
    }

    @Override
    public void cancelPayment(String channelPaymentId) {
        call(existing(Type.PAYMENT, channelPaymentId), (p, ctx) -> {
            payments(p).cancel(ctx, channelPaymentId);
            return null;
        });
    }

    // ---------------------------------------------------------------- 退款

    /** 退款回到原收款连接：按扣款号（PayPal 为 capture）或渠道支付号找绑定，不按当前身份配置重新路由。退款号绑定到同一连接。 */
    @Override
    public ChannelRefundResult refund(ChannelRefundCommand cmd) {
        String bound = bindings.find(code, Type.CHARGE, cmd.channelChargeId());
        String connection = bound != null ? bound : existing(Type.PAYMENT, cmd.channelPaymentId());
        RefundOutcome r = call(connection, (p, ctx) -> refunds(p).refund(ctx, PaymentSpiMappings.refund(cmd)));
        bind(Type.REFUND, r.channelRefundId(), connection, null);
        return PaymentSpiMappings.refundResult(r);
    }

    @Override
    public ChannelRefundResult queryRefund(String channelRefundId) {
        return PaymentSpiMappings.refundResult(call(
                existing(Type.REFUND, channelRefundId), (p, ctx) -> refunds(p).query(ctx, channelRefundId)));
    }

    // ---------------------------------------------------------------- 对账

    /** 逐个连接补拉再合并（M5-3）；包把超过翻页上限的截断标在结果上，这里打点。事件里的拒付号绑定到拉取它的连接。 */
    @Override
    public List<ChannelEventView> listEvents(Instant since) {
        List<ChannelEventView> out = new ArrayList<>();
        for (String connection : connections.connectionsOf(code)) {
            EventPage page = call(connection, (p, ctx) -> reconciliation(p).listEvents(ctx, since));
            if (page.truncated()) {
                log.error(
                        "{} event backfill truncated on {} ({} events): the oldest events since {} were not fetched",
                        code,
                        connection,
                        page.events().size(),
                        since);
                if (meters != null) {
                    meters.counter("shop_payment_event_backfill_truncated", "provider", code)
                            .increment();
                }
            }
            for (PaymentEvent e : page.events()) {
                bindDispute(e, connection);
                out.add(PaymentSpiMappings.event(code, e));
            }
        }
        return out;
    }

    /** 逐个连接取日结算明细再合并（M5-3：settlement_batch 按 (provider, 日) 唯一，一期每个提供方一个连接）。 */
    @Override
    public SettlementBatchView fetchSettlement(LocalDate day) {
        List<SettlementLine> lines = new ArrayList<>();
        for (String connection : connections.connectionsOf(code)) {
            lines.addAll(call(connection, (p, ctx) -> reconciliation(p).fetchSettlement(ctx, day))
                    .lines());
        }
        return PaymentSpiMappings.settlement(code, new SettlementBatch(day, lines));
    }

    private void bindDispute(PaymentEvent e, String connection) {
        if (e != null && e.channelDisputeId() != null) {
            bind(Type.DISPUTE, e.channelDisputeId(), connection, null);
        }
    }

    // ---------------------------------------------------------------- 拒付

    /** 拒付回到原收款连接：拒付号的绑定（webhook、补拉时按收到它的连接写），没有时默认连接。 */
    @Override
    public DisputeQueryResult queryDispute(String channelDisputeId) {
        return PaymentSpiMappings.dispute(call(
                existing(Type.DISPUTE, channelDisputeId),
                (p, ctx) -> disputes(p).query(ctx, channelDisputeId)));
    }

    @Override
    public DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd) {
        return PaymentSpiMappings.dispute(call(
                existing(Type.DISPUTE, cmd.channelDisputeId()),
                (p, ctx) -> disputes(p).submitEvidence(ctx, PaymentSpiMappings.evidence(cmd))));
    }

    @Override
    public DisputeQueryResult acceptDispute(String channelDisputeId) {
        return PaymentSpiMappings.dispute(call(
                existing(Type.DISPUTE, channelDisputeId),
                (p, ctx) -> disputes(p).accept(ctx, channelDisputeId)));
    }

    // ---------------------------------------------------------------- 钱包

    /** 按身份选连接建 Customer，绑定到该连接（换连接后已保存的卡不可用，M5-7：一期不迁移）。 */
    @Override
    public String ensureCustomer(String payerRef) {
        ProviderResult<String> r = exec(null, null, (p, ctx) -> wallet(p).ensureCustomer(ctx, payerRef));
        bind(Type.CUSTOMER, r.value(), r.connectionId(), null);
        return r.value();
    }

    /** 解除绑定：卡属于站点身份当前的收款连接（一期不按卡记连接）。 */
    @Override
    public void detachPaymentMethod(String channelPaymentMethodId) {
        call((p, ctx) -> {
            wallet(p).detachPaymentMethod(ctx, channelPaymentMethodId);
            return null;
        });
    }

    /** 钱包订单按身份选连接；订单号同时是之后 capture 的渠道支付号，两种对象都绑定到该连接。 */
    @Override
    public WalletOrderView createWalletOrder(WalletOrderCommand cmd) {
        ProviderResult<WalletOrder> r =
                exec(null, null, (p, ctx) -> wallet(p).createWalletOrder(ctx, PaymentSpiMappings.walletOrder(cmd)));
        bind(Type.WALLET_ORDER, r.value().channelOrderId(), r.connectionId(), null);
        bind(Type.PAYMENT, r.value().channelOrderId(), r.connectionId(), null);
        return PaymentSpiMappings.walletOrder(code, r.value(), r.connectionId());
    }

    @Override
    public WalletOrderView queryWalletOrder(String channelOrderId) {
        String connection = existing(Type.WALLET_ORDER, channelOrderId);
        return PaymentSpiMappings.walletOrder(
                code, call(connection, (p, ctx) -> wallet(p).queryWalletOrder(ctx, channelOrderId)), connection);
    }

    // ---------------------------------------------------------------- 发货信息（cn-#36）

    /** 回到渠道支付号所属的连接；包没有发货信息端口时 REJECTED（UNSUPPORTED），不抛异常。 */
    @Override
    public com.yuanyuan.channel.payment.api.ChannelPaymentApi.ShippingUploadResult uploadShippingInfo(
            com.yuanyuan.channel.payment.api.ChannelPaymentApi.ShippingUploadCommand cmd) {
        String connection = existing(Type.PAYMENT, cmd.channelPaymentId());
        ShippingInfoResult r = call(
                connection,
                (p, ctx) -> p.shippingInfo()
                        .map(port -> port.upload(ctx, PaymentSpiMappings.shippingInfo(cmd)))
                        .orElse(new ShippingInfoResult(
                                ShippingInfoResult.Outcome.REJECTED, "UNSUPPORTED", "no shipping info port")));
        return new com.yuanyuan.channel.payment.api.ChannelPaymentApi.ShippingUploadResult(
                r.outcome().name(), r.code(), r.message());
    }

    // ---------------------------------------------------------------- 商家收款（iteration-5 #1068）

    private static SellerPayoutPort sellerPayouts(com.yuanyuan.spi.payment.PaymentProvider p) {
        return port(p.sellerPayouts(), "sellerPayouts");
    }

    @Override
    public boolean supportsSellerPayout() {
        return call((p, ctx) -> p.sellerPayouts().isPresent());
    }

    /** 按身份选连接建账户，之后的查询与转账都回到这个连接。 */
    @Override
    public ChannelPaymentApi.SellerAccountView createSellerAccount(ChannelPaymentApi.SellerAccountCommand cmd) {
        ProviderResult<PayoutAccount> r = exec(
                null,
                null,
                (p, ctx) -> sellerPayouts(p)
                        .createAccount(
                                ctx,
                                new PayoutAccountRequest(
                                        cmd.sellerRef(), cmd.email(), cmd.displayName(), cmd.country())));
        bind(Type.SELLER_ACCOUNT, r.value().channelAccountId(), r.connectionId(), null);
        return PaymentSpiMappings.sellerAccount(r.value());
    }

    @Override
    public String sellerOnboardingLink(String channelAccountId, String returnUrl, String refreshUrl) {
        return call(
                existing(Type.SELLER_ACCOUNT, channelAccountId),
                (p, ctx) -> sellerPayouts(p).onboardingLink(ctx, channelAccountId, returnUrl, refreshUrl));
    }

    @Override
    public ChannelPaymentApi.SellerAccountView querySellerAccount(String channelAccountId) {
        return PaymentSpiMappings.sellerAccount(call(
                existing(Type.SELLER_ACCOUNT, channelAccountId),
                (p, ctx) -> sellerPayouts(p).queryAccount(ctx, channelAccountId)));
    }

    @Override
    public ChannelPaymentApi.SellerTransferResult transferToSeller(ChannelPaymentApi.SellerTransferCommand cmd) {
        String connection = existing(Type.SELLER_ACCOUNT, cmd.channelAccountId());
        PayoutResult r = call(
                connection,
                (p, ctx) -> sellerPayouts(p)
                        .transfer(
                                ctx,
                                new PayoutTransferRequest(
                                        cmd.transferNo(),
                                        cmd.attempt(),
                                        cmd.resend(),
                                        cmd.channelAccountId(),
                                        cmd.amount())));
        bind(Type.SELLER_TRANSFER, r.channelId(), connection, null);
        return PaymentSpiMappings.sellerTransfer(r);
    }

    @Override
    public ChannelPaymentApi.SellerTransferResult reverseSellerTransfer(ChannelPaymentApi.SellerReversalCommand cmd) {
        return PaymentSpiMappings.sellerTransfer(call(
                existing(Type.SELLER_TRANSFER, cmd.channelTransferId()),
                (p, ctx) -> sellerPayouts(p)
                        .reverse(
                                ctx,
                                new PayoutReversalRequest(
                                        cmd.reversalNo(),
                                        cmd.attempt(),
                                        cmd.resend(),
                                        cmd.channelTransferId(),
                                        cmd.amount()))));
    }

    // ---------------------------------------------------------------- 合单支付与分账（iteration-5 #1071）

    private static com.yuanyuan.spi.payment.SplitSettlementPort splits(com.yuanyuan.spi.payment.PaymentProvider p) {
        return port(p.splitSettlement(), "splitSettlement");
    }

    /** 分账回到合单所属的连接。 */
    private <R> R split(
            ChannelPaymentApi.SplitKey k, BiFunction<com.yuanyuan.spi.payment.SplitSettlementPort, CallContext, R> fn) {
        return call(existing(Type.PAYMENT, k.channelPaymentId()), (p, ctx) -> fn.apply(splits(p), ctx));
    }

    @Override
    public boolean supportsSplitPayment() {
        // 只看包有没有这个端口，不经熔断：选支付渠道时要用，渠道暂时故障不该变成“不支持”
        try {
            return invoker.provider(CONTRACT, connections.site())
                    .byCode(code)
                    .call((p, ctx) -> p.splitSettlement().isPresent());
        } catch (SpiException e) {
            return false;
        }
    }

    @Override
    public com.yuanyuan.common.Money splitFrozen(ChannelPaymentApi.SplitKey k) {
        return split(k, (port, ctx) -> port.frozen(ctx, PaymentSpiMappings.split(k)));
    }

    @Override
    public ChannelPaymentApi.SellerTransferResult subsidizeSplit(
            ChannelPaymentApi.SplitKey k, String subsidyNo, com.yuanyuan.common.Money amount) {
        return PaymentSpiMappings.sellerTransfer(
                split(k, (port, ctx) -> port.subsidize(ctx, PaymentSpiMappings.split(k), subsidyNo, amount)));
    }

    @Override
    public ChannelPaymentApi.SellerTransferResult settleSplit(
            ChannelPaymentApi.SplitKey k, String settleNo, com.yuanyuan.common.Money platformShare) {
        return PaymentSpiMappings.sellerTransfer(
                split(k, (port, ctx) -> port.settle(ctx, PaymentSpiMappings.split(k), settleNo, platformShare)));
    }

    @Override
    public ChannelPaymentApi.SellerTransferResult giveBackSplit(
            ChannelPaymentApi.SplitKey k, String settleNo, String returnNo, com.yuanyuan.common.Money amount) {
        return PaymentSpiMappings.sellerTransfer(
                split(k, (port, ctx) -> port.giveBack(ctx, PaymentSpiMappings.split(k), settleNo, returnNo, amount)));
    }

    // ---------------------------------------------------------------- 商家进件（iteration-5 #1072）

    private static com.yuanyuan.spi.payment.SellerApplymentPort applyments(com.yuanyuan.spi.payment.PaymentProvider p) {
        return port(p.sellerApplyments(), "sellerApplyments");
    }

    @Override
    public boolean supportsSellerApplyment() {
        try {
            return invoker.provider(CONTRACT, connections.site())
                    .byCode(code)
                    .call((p, ctx) -> p.sellerApplyments().isPresent());
        } catch (SpiException e) {
            return false;
        }
    }

    @Override
    public String uploadApplymentImage(String fileName, byte[] content) {
        return call((p, ctx) -> applyments(p).uploadImage(ctx, fileName, content));
    }

    @Override
    public ChannelPaymentApi.ApplymentView submitApplyment(ChannelPaymentApi.ApplymentCommand cmd) {
        ProviderResult<com.yuanyuan.spi.payment.ApplymentStatus> r = exec(
                null,
                bindings.find(code, Type.SELLER_APPLYMENT, cmd.applymentNo()),
                (p, ctx) -> applyments(p).submit(ctx, PaymentSpiMappings.applyment(cmd)));
        bind(Type.SELLER_APPLYMENT, cmd.applymentNo(), r.connectionId(), null);
        return PaymentSpiMappings.applyment(r.value());
    }

    @Override
    public ChannelPaymentApi.ApplymentView queryApplyment(String applymentNo) {
        String connection = existing(Type.SELLER_APPLYMENT, applymentNo);
        com.yuanyuan.spi.payment.ApplymentStatus a =
                call(connection, (p, ctx) -> applyments(p).query(ctx, applymentNo));
        bind(Type.SELLER_ACCOUNT, a.channelAccountId(), connection, null);
        return PaymentSpiMappings.applyment(a);
    }

    // ---------------------------------------------------------------- webhook

    @Override
    public ParsedWebhook parseWebhook(Map<String, String> headers, byte[] body) {
        return parseWebhook(null, headers, body);
    }

    /**
     * 按连接验签（新路径 {@code /webhooks/payment/{code}/{connectionId}}）；旧路径用默认连接。webhook 不看就绪（密钥为空由包拒绝）。
     * 拒付事件的拒付号绑定到收到它的连接（之后的证据提交、接受拒付回到这个连接）。
     */
    @Override
    public ParsedWebhook parseWebhook(String connectionId, Map<String, String> headers, byte[] body) {
        try {
            ProviderResult<com.yuanyuan.spi.payment.ParsedWebhook> r = invoker.provider(CONTRACT, connections.site())
                    .byCode(code)
                    .connection(connectionId != null ? connectionId : connections.defaultConnection(code))
                    .execute((p, ctx) -> p.webhooks().parse(ctx, new WebhookRequest(headers, body)));
            bindDispute(r.value().event(), r.connectionId());
            return PaymentSpiMappings.webhook(code, r.value());
        } catch (SpiException e) {
            if (e.kind() == SpiException.Kind.INVALID_REQUEST && e.reasonCode().isEmpty()) {
                // 连接不存在或不属于该提供方：按验签失败拒绝（web-hook 回 400），不暴露连接是否存在
                throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
            }
            throw errors.translate(code, e);
        }
    }
}
