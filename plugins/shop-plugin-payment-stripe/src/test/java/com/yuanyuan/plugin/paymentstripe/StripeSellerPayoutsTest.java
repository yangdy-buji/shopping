package com.yuanyuan.plugin.paymentstripe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PayoutAccount;
import com.yuanyuan.spi.payment.PayoutAccountRequest;
import com.yuanyuan.spi.payment.PayoutResult;
import com.yuanyuan.spi.payment.PayoutReversalRequest;
import com.yuanyuan.spi.payment.PayoutTransferRequest;
import com.yuanyuan.spi.payment.SellerPayoutPort;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Request;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Response;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Stripe Connect 开户、转账与撤回（iteration-5 #1068）：请求内容、状态换算、重发不重复转账。 */
class StripeSellerPayoutsTest {

    final RecordingHttpServer server = new RecordingHttpServer();
    final SellerPayoutPort payouts = new StripePaymentProvider().sellerPayouts().orElseThrow();
    CallContext ctx;

    @BeforeEach
    void start() {
        ctx = TckCallContexts.of(
                Map.of("apiKey", "sk_test_stub", "webhookSecret", "whsec"),
                Map.of("base-url", server.baseUrl(), "max-network-retries", "0"));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    static String account(String transfers, String entries) {
        return "{\"id\":\"acct_1\",\"object\":\"v2.core.account\",\"configuration\":{\"recipient\":{\"capabilities\":"
                + "{\"stripe_balance\":{\"stripe_transfers\":{\"status\":\"" + transfers + "\"}}}}},"
                + "\"requirements\":{\"entries\":[" + entries + "]}}";
    }

    static final String NEEDS_BANK =
            "{\"awaiting_action_from\":\"user\",\"description\":\"external_account\"},{\"awaiting_action_from\":\"stripe\","
                    + "\"description\":\"identity\"}";

    @Test
    void createsRecipientAccountAndOnboardingLink() {
        server.respondWith(r -> r.path().startsWith("/v2/core/account_links")
                ? Response.json("{\"object\":\"v2.core.account_link\",\"url\":\"https://connect.stripe.com/x\"}")
                : Response.json(account("restricted", NEEDS_BANK)));
        PayoutAccount a =
                payouts.createAccount(ctx, new PayoutAccountRequest("77", "owner@example.test", "Acme", "US"));
        assertThat(a)
                .isEqualTo(new PayoutAccount("acct_1", PayoutAccount.Status.ONBOARDING, List.of("external_account")));
        Request create = server.requests().getFirst();
        assertThat(create.pathOnly()).isEqualTo("/v2/core/accounts");
        assertThat(create.header("Idempotency-Key")).isEqualTo("seller-account:77");
        assertThat(create.body())
                .contains(
                        "\"dashboard\":\"express\"",
                        "\"country\":\"us\"",
                        "\"losses_collector\":\"application\"",
                        "\"fees_collector\":\"application\"",
                        "\"requested\":true");

        assertThat(payouts.onboardingLink(ctx, "acct_1", "https://s.test/done", "https://s.test/retry"))
                .isEqualTo("https://connect.stripe.com/x");
        assertThat(server.requests().getLast().body())
                .contains("\"account_onboarding\"", "https://s.test/done", "https://s.test/retry");
    }

    @Test
    void mapsAccountStatus() {
        assertThat(status("active", "")).isEqualTo(PayoutAccount.Status.ACTIVE);
        assertThat(status("pending", "")).isEqualTo(PayoutAccount.Status.REVIEWING);
        assertThat(status("pending", NEEDS_BANK)).isEqualTo(PayoutAccount.Status.ONBOARDING);
        assertThat(status("restricted", "")).isEqualTo(PayoutAccount.Status.DISABLED);
        assertThat(status("unsupported", NEEDS_BANK)).isEqualTo(PayoutAccount.Status.DISABLED);
    }

    PayoutAccount.Status status(String transfers, String entries) {
        server.respondWith(r -> Response.json(account(transfers, entries)));
        return payouts.queryAccount(ctx, "acct_1").status();
    }

    static PayoutTransferRequest transfer(int attempt, boolean resend) {
        return new PayoutTransferRequest("ST1", attempt, resend, "acct_1", Money.usd("12.34"));
    }

    @Test
    void transfersOnceAndLooksUpBeforeResending() {
        server.respondWith(r -> Response.json("{\"id\":\"tr_1\",\"object\":\"transfer\"}"));
        assertThat(payouts.transfer(ctx, transfer(1, false))).isEqualTo(PayoutResult.done("tr_1"));
        Request sent = server.requests().getFirst();
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.header("Idempotency-Key")).isEqualTo("ST1:1");
        assertThat(sent.body()).contains("amount=1234", "currency=usd", "destination=acct_1", "transfer_group=ST1");

        // 渠道侧其实已成功：查到就返回，不再转
        server.clear();
        server.respondWith(
                r -> Response.json("{\"object\":\"list\",\"data\":[{\"id\":\"tr_1\",\"object\":\"transfer\"}]}"));
        assertThat(payouts.transfer(ctx, transfer(1, true))).isEqualTo(PayoutResult.done("tr_1"));
        assertThat(server.requests()).singleElement().satisfies(r -> {
            assertThat(r.method()).isEqualTo("GET");
            assertThat(r.path()).contains("transfer_group=ST1");
        });

        // 没查到：接着转
        server.clear();
        server.respondWith(r -> "GET".equals(r.method())
                ? Response.json("{\"object\":\"list\",\"data\":[]}")
                : Response.json("{\"id\":\"tr_2\",\"object\":\"transfer\"}"));
        assertThat(payouts.transfer(ctx, transfer(2, true))).isEqualTo(PayoutResult.done("tr_2"));
        assertThat(server.requests().getLast().header("Idempotency-Key")).isEqualTo("ST1:2");
    }

    static Response error(int status, String code) {
        return Response.json(
                status, "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"" + code + "\",\"message\":\"m\"}}");
    }

    @Test
    void refusalsAreResultsButOutagesAreNot() {
        server.respondWith(r -> error(400, "balance_insufficient"));
        assertThat(payouts.transfer(ctx, transfer(1, false)).outcome())
                .isEqualTo(PayoutResult.Outcome.INSUFFICIENT_BALANCE);
        server.respondWith(r -> error(400, "account_invalid"));
        assertThat(payouts.transfer(ctx, transfer(1, false)))
                .isEqualTo(new PayoutResult(PayoutResult.Outcome.REJECTED, null, "account_invalid"));
        assertKind(500, SpiException.Kind.UNKNOWN_OUTCOME);
        assertKind(429, SpiException.Kind.RATE_LIMITED);
        assertKind(401, SpiException.Kind.AUTH_FAILED);
        // v2 接口的 400 是请求非法，不是结果未知
        server.respondWith(r -> error(400, "invalid_fields"));
        assertThatThrownBy(() -> payouts.queryAccount(ctx, "acct_1"))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST));
    }

    void assertKind(int status, SpiException.Kind kind) {
        server.respondWith(r -> error(status, "x"));
        assertThatThrownBy(() -> payouts.transfer(ctx, transfer(1, false)))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(kind));
    }

    @Test
    void reversesPartOfATransferOnce() {
        server.respondWith(r -> Response.json("{\"id\":\"trr_1\",\"object\":\"transfer_reversal\"}"));
        PayoutReversalRequest first = new PayoutReversalRequest("SR1", 1, false, "tr_1", Money.usd("5.00"));
        assertThat(payouts.reverse(ctx, first)).isEqualTo(PayoutResult.done("trr_1"));
        assertThat(server.requests().getFirst().pathOnly()).isEqualTo("/v1/transfers/tr_1/reversals");
        assertThat(server.requests().getFirst().body()).contains("amount=500", "SR1");

        server.clear();
        server.respondWith(
                r -> Response.json(
                        "{\"object\":\"list\",\"data\":[{\"id\":\"trr_0\",\"object\":\"transfer_reversal\",\"metadata\":{}},"
                                + "{\"id\":\"trr_1\",\"object\":\"transfer_reversal\",\"metadata\":{\"reversal_no\":\"SR1\"}}]}"));
        assertThat(payouts.reverse(ctx, new PayoutReversalRequest("SR1", 1, true, "tr_1", Money.usd("5.00"))))
                .isEqualTo(PayoutResult.done("trr_1"));
        assertThat(server.requests()).hasSize(1);
    }
}
