package com.yuanyuan.spi.tck.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.DisputeEvidence;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.PaymentCapability;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentProvider;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.WalletOrderRequest;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Request;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Response;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 支付契约的 TCK（平台 SPI 计划 M5 步骤 1）。包的 {@code <Code>PaymentProviderTckTest} 继承本类，交出一个按场景应答的「渠道」：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）
 *   <li>写操作必带平台给的幂等键：建单 txnNo、确认以 txnNo 开头、退款 attemptNo、提交证据用提交记录号、钱包建单 requestId；同样的输入两次发出同样的键
 *   <li>错误分类：401 / 403 → AUTH_FAILED；429 → RATE_LIMITED；5xx → RETRYABLE 或 UNKNOWN_OUTCOME；对象不存在 → INVALID_REQUEST（TOKEN_INVALID）；
 *       其余 4xx → INVALID_REQUEST（STATE）；已全额退款 → BUSINESS_REJECTED（ALREADY_REFUNDED）
 *   <li>业务拒绝（卡被拒）是结果，不抛异常；没有服务端确认的渠道（{@link #hasConfirmStep()}）查询结果为 FAILED 且带失败码
 *   <li>webhook 错签名抛 INVALID_REQUEST（WEBHOOK_SIGNATURE_INVALID）
 *   <li>凭证不齐时 health 为 DOWN（平台据此判断渠道未就绪），齐全时 UP，且 health 不访问外部系统
 *   <li>标准模型的 toString 不含卡号后四位以外的卡信息与邮箱
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class PaymentProviderTck extends PackageTck {

    /** 支付契约的能力 → 端口。 */
    public static final ContractSpec<PaymentProvider> SPEC = ContractSpec.of(PaymentProvider.class)
            .port(
                    "payments",
                    PaymentProvider::payments,
                    names(
                            PaymentCapability.CARD,
                            PaymentCapability.APPLE_PAY,
                            PaymentCapability.GOOGLE_PAY,
                            PaymentCapability.PAYPAL_WALLET,
                            PaymentCapability.WECHAT_PAY,
                            PaymentCapability.ALIPAY))
            .port(
                    "refunds",
                    PaymentProvider::refunds,
                    names(PaymentCapability.REFUND, PaymentCapability.PARTIAL_REFUND))
            .port(
                    "disputes",
                    PaymentProvider::disputes,
                    names(PaymentCapability.DISPUTE_EVIDENCE, PaymentCapability.DISPUTE_ACCEPT))
            .port(
                    "reconciliation",
                    PaymentProvider::reconciliation,
                    names(PaymentCapability.SETTLEMENT_REPORT, PaymentCapability.EVENT_BACKFILL))
            .port(
                    "wallet",
                    PaymentProvider::wallet,
                    names(PaymentCapability.SAVED_METHODS, PaymentCapability.WALLET_ORDER))
            .port("shippingInfo", PaymentProvider::shippingInfo, names(PaymentCapability.SHIPPING_INFO))
            .port("sellerPayouts", PaymentProvider::sellerPayouts, names(PaymentCapability.SELLER_PAYOUT))
            .port("splitSettlement", PaymentProvider::splitSettlement, names(PaymentCapability.SPLIT_SETTLEMENT))
            .port("sellerApplyments", PaymentProvider::sellerApplyments, names(PaymentCapability.SELLER_APPLYMENT))
            .build();

    /** 「渠道」要模拟的场景。 */
    public enum Scenario {
        /** 正常应答。 */
        OK,
        /** 确认时卡 / 资金来源被拒。 */
        DECLINED,
        /** 退款时该笔已全额退款。 */
        ALREADY_REFUNDED,
        /** 对象不存在（Stripe resource_missing、PayPal 404）。 */
        NOT_FOUND,
        /** 其余 4xx（状态不符）。 */
        BAD_STATE,
        /** 401。 */
        AUTH_FAILED,
        /** 429。 */
        RATE_LIMITED,
        /** 500。 */
        SERVER_ERROR
    }

    private RecordingHttpServer server;

    // ---------------------------------------------------------------- 包测试实现

    /** 指向录制服务器的连接参数（base-url 等）。 */
    protected abstract Map<String, String> settings(String baseUrl);

    /** 齐全的凭证（测试值）。 */
    protected abstract Map<String, String> credentials();

    /** 渠道的幂等请求头名（如 {@code Idempotency-Key}、{@code PayPal-Request-Id}）。 */
    protected abstract String idempotencyHeader();

    /** 按场景应答一个请求（含 OAuth 换令牌之类的辅助请求）。 */
    protected abstract Response respond(Request request, Scenario scenario);

    /** 一个签名不对的 webhook 请求（渠道验签接口也按 {@link Scenario#OK} 应答「签名不符」）。 */
    protected abstract WebhookRequest badlySignedWebhook();

    /**
     * 从一个请求里取平台给的幂等键；缺省读 {@link #idempotencyHeader()}。幂等键放在请求体里的渠道（微信支付的 out_trade_no、
     * out_refund_no，中国站 cn-#30）覆盖本方法。没带时返回空。
     */
    protected String idempotencyKey(Request request) {
        return request.header(idempotencyHeader());
    }

    /** 一个包里有多个支付提供方时，本测试测哪一个（契约 1.5，#1070）；缺省为空，要求包里只有一个。 */
    protected String providerCode() {
        return null;
    }

    /**
     * 是否有服务端确认（Stripe 确认 PaymentIntent、PayPal capture）；缺省有。买家在渠道侧付款、结果以回调与查询为准的渠道
     * （微信支付 JSAPI / Native，cn-#30）返回 false：基类不检查确认的幂等键，业务拒绝改为检查查询结果是 FAILED 且带渠道失败码。
     */
    protected boolean hasConfirmStep() {
        return true;
    }

    /**
     * 建单是否访问渠道；缺省是。只在本地签好跳转地址、买家打开地址时渠道才建单的渠道（支付宝电脑 / 手机网站支付，中国站 cn-#32）返回 false：
     * 基类改为检查建单不访问渠道、返回的前端动作里带平台的 txnNo（渠道的幂等键在跳转地址里）。
     */
    protected boolean createCallsChannel() {
        return true;
    }

    /**
     * 查询渠道上不存在的支付单是否按「等待买家付款」返回；缺省否（抛 INVALID_REQUEST / TOKEN_INVALID）。买家打开跳转地址前渠道上没有这笔单的渠道
     * （支付宝，cn-#32）返回 true：基类改为检查 {@link Scenario#NOT_FOUND} 下查询结果为 REQUIRES_PAYMENT_METHOD。
     */
    protected boolean unknownPaymentIsAwaiting() {
        return false;
    }

    /**
     * 渠道是否有「付款失败」状态；缺省有。支付宝的交易只有等待付款、成功、完结、关闭（付不了款的买家留在收银台），返回 false 时基类不检查业务拒绝。
     */
    protected boolean reportsDeclines() {
        return true;
    }

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final PaymentProvider provider() {
        List<PaymentProvider> found = packageUnderTest().providers().stream()
                .filter(PaymentProvider.class::isInstance)
                .map(PaymentProvider.class::cast)
                .filter(p -> providerCode() == null
                        || providerCode().equals(p.descriptor().code()))
                .toList();
        assertThat(found).as("payment providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    protected final RecordingHttpServer server() {
        if (server == null) {
            server = new RecordingHttpServer();
        }
        return server;
    }

    protected final CallContext ctx() {
        return TckCallContexts.of(credentials(), settings(server().baseUrl()));
    }

    protected final void scenario(Scenario s) {
        server().clear();
        server().respondWith(r -> respond(r, s));
    }

    protected final boolean declares(PaymentCapability c) {
        return provider().descriptor().declares(c.name());
    }

    @BeforeEach
    void resetServer() {
        scenario(Scenario.OK);
    }

    @AfterAll
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    public void descriptorIsPaymentProvider() {
        CapabilityProvider p = provider();
        assertThat(p).isInstanceOf(PaymentProvider.class);
        assertThat(p.descriptor().capabilities()).isNotEmpty();
    }

    @Test
    public void writesCarryThePlatformIdempotencyKeys() {
        PaymentProvider p = provider();
        CallContext ctx = ctx();
        if (declares(PaymentCapability.CARD)
                || declares(PaymentCapability.WECHAT_PAY)
                || declares(PaymentCapability.ALIPAY)) {
            PaymentOutcome created = p.payments().orElseThrow().create(ctx, createRequest());
            if (createCallsChannel()) {
                assertThat(keysSent()).as("create carries txnNo").contains("TXN-TCK-1");
            } else {
                assertThat(server().requests()).as("create is signed locally").isEmpty();
                assertThat(created.frontAction().value())
                        .as("front action carries txnNo")
                        .contains("TXN-TCK-1");
            }
        }
        if (p.payments().isPresent() && hasConfirmStep()) {
            server().clear();
            p.payments().orElseThrow().confirm(ctx, new ConfirmRequest("TXN-TCK-1", "PAYTCK1", "PAYTCK1"));
            List<String> first = keysSent();
            assertThat(first).as("confirm key starts with txnNo").anyMatch(k -> k.startsWith("TXN-TCK-1"));
            server().clear();
            p.payments().orElseThrow().confirm(ctx, new ConfirmRequest("TXN-TCK-1", "PAYTCK1", "PAYTCK1"));
            assertThat(keysSent()).as("same input, same key").isEqualTo(first);
        }
        if (declares(PaymentCapability.REFUND)) {
            server().clear();
            p.refunds().orElseThrow().refund(ctx, refundRequest());
            assertThat(keysSent()).as("refund carries attemptNo").contains("ATT-TCK-1");
        }
        if (declares(PaymentCapability.DISPUTE_EVIDENCE)) {
            server().clear();
            p.disputes()
                    .orElseThrow()
                    .submitEvidence(
                            ctx,
                            new DisputeEvidence("DPTCK1", "SUB-TCK-1", Map.of("product_description", "A lamp"), false));
            assertThat(keysSent()).as("evidence carries the submission no").contains("SUB-TCK-1");
        }
        if (declares(PaymentCapability.WALLET_ORDER)) {
            server().clear();
            p.wallet()
                    .orElseThrow()
                    .createWalletOrder(
                            ctx, new WalletOrderRequest("REQ-TCK-1", Money.usd("10.00"), "bind", "Order", null, null));
            assertThat(keysSent()).as("wallet order carries requestId").contains("REQ-TCK-1");
        }
    }

    @Test
    public void declinedPaymentsAreResultsNotExceptions() {
        PaymentProvider p = provider();
        if (p.payments().isEmpty() || !reportsDeclines()) {
            return;
        }
        scenario(Scenario.DECLINED);
        if (!hasConfirmStep()) {
            PaymentDetails d = p.payments().orElseThrow().query(ctx(), "PAYTCK2");
            assertThat(d.status()).isEqualTo(PaymentStatus.FAILED);
            assertThat(d.channelFailCode()).isNotBlank();
            return;
        }
        PaymentOutcome o =
                p.payments().orElseThrow().confirm(ctx(), new ConfirmRequest("TXN-TCK-2", "PAYTCK2", "PAYTCK2"));
        assertThat(o).isInstanceOf(PaymentOutcome.Failed.class);
        assertThat(((PaymentOutcome.Failed) o).channelFailCode()).isNotBlank();
    }

    @Test
    public void alreadyRefundedIsABusinessRejection() {
        PaymentProvider p = provider();
        if (!declares(PaymentCapability.REFUND)) {
            return;
        }
        scenario(Scenario.ALREADY_REFUNDED);
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> p.refunds().orElseThrow().refund(ctx(), refundRequest()));
        assertThat(e).isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.BUSINESS_REJECTED);
        assertThat(e.reasonCode()).contains(PaymentReasons.ALREADY_REFUNDED);
    }

    @Test
    public void channelErrorsAreClassified() {
        PaymentProvider p = provider();
        if (p.payments().isEmpty()) {
            return;
        }
        assertQueryFails(Scenario.AUTH_FAILED, Set.of(SpiException.Kind.AUTH_FAILED), null);
        assertQueryFails(Scenario.RATE_LIMITED, Set.of(SpiException.Kind.RATE_LIMITED), null);
        assertQueryFails(
                Scenario.SERVER_ERROR, Set.of(SpiException.Kind.RETRYABLE, SpiException.Kind.UNKNOWN_OUTCOME), null);
        if (unknownPaymentIsAwaiting()) {
            scenario(Scenario.NOT_FOUND);
            assertThat(p.payments().orElseThrow().query(ctx(), "PAYTCK3").status())
                    .as("unknown payment is awaiting the buyer")
                    .isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        } else {
            assertQueryFails(
                    Scenario.NOT_FOUND, Set.of(SpiException.Kind.INVALID_REQUEST), PaymentReasons.TOKEN_INVALID);
        }
        assertQueryFails(Scenario.BAD_STATE, Set.of(SpiException.Kind.INVALID_REQUEST), PaymentReasons.STATE);
    }

    private void assertQueryFails(Scenario s, Set<SpiException.Kind> kinds, String reason) {
        scenario(s);
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().payments().orElseThrow().query(ctx(), "PAYTCK3"));
        assertThat(e).as("query under %s", s).isNotNull();
        assertThat(e.kind()).as("kind under %s", s).isIn(kinds);
        assertThat(e.notSent()).as("only the runtime marks not-sent").isFalse();
        if (reason != null) {
            assertThat(e.reasonCode()).as("reason under %s", s).contains(reason);
        }
    }

    @Test
    public void badWebhookSignaturesAreInvalidRequests() {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().webhooks().parse(ctx(), badlySignedWebhook()));
        assertThat(e).isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(PaymentReasons.WEBHOOK_SIGNATURE_INVALID);
        assertThatThrownBy(() -> provider()
                        .webhooks()
                        .parse(
                                com.yuanyuan.spi.tck.payment.TckCallContexts.of(Map.of(), settings(server().baseUrl())),
                                badlySignedWebhook()))
                .as("no webhook secret configured: fail closed")
                .isInstanceOfSatisfying(
                        SpiException.class,
                        x -> assertThat(x.reasonCode()).contains(PaymentReasons.WEBHOOK_SIGNATURE_INVALID));
    }

    @Test
    public void healthFollowsCredentialsWithoutCallingTheChannel() {
        server().clear();
        HealthStatus up = provider().health(ctx());
        assertThat(up.state()).isEqualTo(HealthStatus.State.UP);
        HealthStatus down = provider().health(TckCallContexts.of(Map.of(), settings(server().baseUrl())));
        assertThat(down.state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(server().requests()).as("health must not call the channel").isEmpty();
    }

    @Test
    public void modelToStringsHideCardDetailsAndEmails() {
        MethodPreview card = new MethodPreview("pm_1", MethodType.CARD, "fp_hidden", "visa", "4242", 12, 2031, "US");
        assertThat(card.toString()).contains("4242").doesNotContain("fp_hidden", "2031");
        assertThat(new DisputeEvidence("dp", "k", Map.of("customer_email_address", "x@y.test"), true).toString())
                .doesNotContain("x@y.test");
    }

    // ---------------------------------------------------------------- 工具

    protected CreatePaymentRequest createRequest() {
        return new CreatePaymentRequest(
                "TXN-TCK-1",
                "PAY-TCK-1",
                Money.usd("10.00"),
                EnumSet.of(MethodType.CARD),
                null,
                null,
                null,
                null,
                null,
                "P-TCK-1",
                Map.of());
    }

    protected RefundRequest refundRequest() {
        return new RefundRequest(
                "ATT-TCK-1", "R-TCK-1", "PAYTCK1", "CHGTCK1", Money.usd("1.00"), "requested", Map.of());
    }

    /** 本轮发出的请求里带的幂等键（按发出顺序，去掉没带的）。 */
    protected final List<String> keysSent() {
        return server().requests().stream()
                .map(this::idempotencyKey)
                .filter(k -> k != null && !k.isBlank())
                .toList();
    }

    private static String[] names(PaymentCapability... cs) {
        return java.util.Arrays.stream(cs).map(Enum::name).toArray(String[]::new);
    }
}
