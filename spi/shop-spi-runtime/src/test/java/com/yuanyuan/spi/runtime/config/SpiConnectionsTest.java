package com.yuanyuan.spi.runtime.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.SpiException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SpiConnectionsTest {

    private static MockEnvironment env() {
        return new MockEnvironment()
                .withProperty("shop.biz.connections.stripe-vsmall.provider", "stripe")
                .withProperty("shop.biz.connections.stripe-vsmall.environment", "LIVE")
                .withProperty("shop.biz.connections.stripe-vsmall.credential-ref", "env:STRIPE_API_KEY")
                .withProperty("shop.biz.connections.stripe-vsmall.account-ref", "acct_vsmall")
                .withProperty("shop.biz.connections.stripe-vsmall.settings.statementDescriptor", "VSMALL")
                .withProperty("shop.biz.connections.stripe-s1024.provider", "stripe")
                .withProperty("shop.biz.connections.stripe-s1024.credential-ref", "secret:prod/stripe/s1024")
                .withProperty("shop.biz.connections.paypal-main.provider", "paypal")
                .withProperty("shop.biz.connections.paypal-main.credentials.client-id", "env:PAYPAL_CLIENT_ID")
                .withProperty("shop.biz.default-connections.payment.stripe", "stripe-vsmall");
    }

    @Test
    void bindsConnectionsFromSpringConfig() {
        SpiConnections connections = SpiConnections.from(env());
        ConnectionSettings stripe = connections.find("stripe-vsmall").orElseThrow();
        assertThat(stripe.provider()).isEqualTo("stripe");
        assertThat(stripe.environment()).isEqualTo(ConnectionRef.Environment.LIVE);
        assertThat(stripe.credentialRef()).isEqualTo("env:STRIPE_API_KEY");
        assertThat(stripe.accountRef()).isEqualTo("acct_vsmall");
        assertThat(stripe.settings()).containsEntry("statementDescriptor", "VSMALL");
        assertThat(connections.find("stripe-s1024").orElseThrow().environment())
                .isEqualTo(ConnectionRef.Environment.SANDBOX);
        assertThat(connections.find("paypal-main").orElseThrow().credentials())
                .containsEntry("client-id", "env:PAYPAL_CLIENT_ID");
        assertThat(connections.ofProvider("stripe")).containsExactly("stripe-s1024", "stripe-vsmall");
    }

    @Test
    void picksExplicitThenIdentityThenDefaultConnection() {
        SpiConnections connections = SpiConnections.from(env());

        SpiConnections.Resolved byDefault = connections.resolve("payment", "stripe", null, null);
        assertThat(byDefault.ref().connectionId()).isEqualTo("stripe-vsmall");
        assertThat(byDefault.isDefault()).isTrue();

        SpiConnections.Resolved byIdentity = connections.resolve("payment", "stripe", null, "stripe-s1024");
        assertThat(byIdentity.ref().connectionId()).isEqualTo("stripe-s1024");
        assertThat(byIdentity.isDefault()).isFalse();

        SpiConnections.Resolved explicit = connections.resolve("payment", "stripe", "stripe-vsmall", "stripe-s1024");
        assertThat(explicit.ref().connectionId()).isEqualTo("stripe-vsmall");
        assertThat(explicit.ref().accountRef()).isEqualTo("acct_vsmall");
        assertThat(explicit.ref().isLive()).isTrue();

        // 只登记了一个 paypal 连接：它就是默认连接
        assertThat(connections.resolve("payment", "paypal", null, null).ref().connectionId())
                .isEqualTo("paypal-main");
    }

    @Test
    void providersWithoutConnectionsGetAnImplicitSandboxConnection() {
        SpiConnections.Resolved implicit = SpiConnections.from(env()).resolve("test-echo", "alpha", null, null);
        assertThat(implicit.ref().connectionId()).isEqualTo("alpha");
        assertThat(implicit.ref().environment()).isEqualTo(ConnectionRef.Environment.SANDBOX);
        assertThat(implicit.isDefault()).isTrue();
        assertThat(implicit.settings().credentialRef()).isNull();
    }

    @Test
    void rejectsUnknownOrForeignConnections() {
        SpiConnections connections = SpiConnections.from(env());
        assertThatThrownBy(() -> connections.resolve("payment", "stripe", "nope", null))
                .isInstanceOf(SpiException.class)
                .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST));
        assertThatThrownBy(() -> connections.resolve("payment", "stripe", "paypal-main", null))
                .isInstanceOf(SpiException.class)
                .hasMessageContaining("belongs to paypal");
    }

    @Test
    void rejectsBadConfigurationAtLoad() {
        assertThatThrownBy(() -> SpiConnections.from(new MockEnvironment()
                        .withProperty("shop.biz.connections.x.provider", "stripe")
                        .withProperty("shop.biz.connections.x.credential-ref", "sk_live_plaintext")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SpiConnections.from(
                        new MockEnvironment().withProperty("shop.biz.connections.x.credential-ref", "env:A")))
                .hasMessageContaining("provider is required");
        assertThatThrownBy(() -> SpiConnections.from(new MockEnvironment()
                        .withProperty("shop.biz.connections.x.provider", "paypal")
                        .withProperty("shop.biz.default-connections.payment.stripe", "x")))
                .hasMessageContaining("unknown connection x");
    }
}
