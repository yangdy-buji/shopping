package com.yuanyuan.spi.runtime.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.SpiException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CredentialRefsTest {

    private final Map<String, String> vars = Map.of(
            "STRIPE_API_KEY", "sk_test_1",
            "NEW_KEY", "",
            "SHOP_SECRET_PROD_STRIPE_VSMALL", "sk_live_2",
            "PAYPAL_CLIENT_ID", "cid",
            "PAYPAL_CLIENT_SECRET", "csecret");
    private final CredentialRefs refs = new CredentialRefs(vars::get);

    @Test
    void envReadsTheVariableAndFallsBackAlongTheAlternatives() {
        assertThat(refs.resolve("env:STRIPE_API_KEY")).contains("sk_test_1");
        // 第一个为空串、第二个缺失，回落到第三个
        assertThat(refs.resolve("env:NEW_KEY|MISSING|STRIPE_API_KEY")).contains("sk_test_1");
        assertThat(refs.resolve("env:MISSING")).isEmpty();
        assertThat(refs.resolve(null)).isEmpty();
        assertThat(refs.resolve(" ")).isEmpty();
    }

    @Test
    void secretPathMapsToTheVariableInjectedByTheDeployScript() {
        assertThat(CredentialRefs.secretVariable("secret:prod/stripe/vsmall"))
                .isEqualTo("SHOP_SECRET_PROD_STRIPE_VSMALL");
        assertThat(CredentialRefs.secretVariable("secret:/dev/easy-post.main/"))
                .isEqualTo("SHOP_SECRET_DEV_EASY_POST_MAIN");
        assertThat(refs.resolve("secret:prod/stripe/vsmall")).contains("sk_live_2");
        assertThat(refs.resolve("secret:prod/stripe/s1024")).isEmpty();
    }

    @Test
    void rejectsPlaintextAndUnknownSchemes() {
        assertThatThrownBy(() -> CredentialRefs.validate("sk_live_plaintext"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("sk_live_plaintext");
        assertThatThrownBy(() -> CredentialRefs.validate("vault:x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CredentialRefs.validate("env:BAD NAME")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CredentialRefs.validate("secret:")).isInstanceOf(IllegalArgumentException.class);
        CredentialRefs.validate("env:A|B_2");
        CredentialRefs.validate("secret:prod/x");
        CredentialRefs.validate(null);
    }

    @Test
    void accessorUsesPerNameRefsThenTheConnectionDefaultAndNeverPrintsSecrets() {
        RefCredentialAccessor stripe = new RefCredentialAccessor("stripe-vsmall", "env:STRIPE_API_KEY", Map.of(), refs);
        assertThat(stripe.get("api-key")).contains("sk_test_1");
        assertThat(stripe.require("api-key")).isEqualTo("sk_test_1");

        RefCredentialAccessor paypal = new RefCredentialAccessor(
                "paypal-main",
                null,
                Map.of("client-id", "env:PAYPAL_CLIENT_ID", "client-secret", "env:PAYPAL_CLIENT_SECRET"),
                refs);
        assertThat(paypal.get("client-id")).contains("cid");
        assertThat(paypal.get("client-secret")).contains("csecret");
        assertThat(paypal.get("api-key")).isEmpty();
        assertThatThrownBy(() -> paypal.require("api-key"))
                .isInstanceOf(SpiException.class)
                .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.AUTH_FAILED));

        assertThat(stripe.toString()).doesNotContain("sk_test_1").contains("stripe-vsmall");
        assertThat(paypal.toString()).doesNotContain("cid").doesNotContain("csecret");
    }
}
