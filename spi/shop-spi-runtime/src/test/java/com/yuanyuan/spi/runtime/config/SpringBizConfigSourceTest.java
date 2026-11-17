package com.yuanyuan.spi.runtime.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.bmf.spec.BizCodeHierarchy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SpringBizConfigSourceTest {

    private static MockEnvironment env() {
        return new MockEnvironment()
                // YAML 里不加方括号的写法：点号把身份编码拆成了嵌套
                .withProperty("shop.biz.identities.2c.capabilities.tax.provider", "stripe-tax")
                .withProperty("shop.biz.identities.2c.capabilities.messaging.providers[0]", "ses")
                .withProperty("shop.biz.identities.2c.capabilities.messaging.providers[1]", "twilio")
                .withProperty("shop.biz.identities.vsmall.2c.capabilities.payment.providers[0]", "stripe")
                .withProperty("shop.biz.identities.vsmall.2c.capabilities.payment.providers[1]", "paypal")
                .withProperty(
                        "shop.biz.identities.vsmall.2c.capabilities.payment.settings.stripe.connection",
                        "stripe-vsmall")
                // 加方括号的写法：身份编码整体作为键
                .withProperty("shop.biz.identities[self.vsmall.2c].settings.returnAddressId", "1")
                .withProperty(
                        "shop.biz.identities[dropship.self.vsmall.2c].capabilities.supply.providers[0]", "cj");
    }

    @Test
    void readsIdentitiesWrittenWithOrWithoutBracketsAndRebuildsLists() {
        Map<String, ? extends Map<String, ?>> loaded = new SpringBizConfigSource(env()).load();

        assertThat(loaded).containsOnlyKeys("2c", "vsmall.2c", "self.vsmall.2c", "dropship.self.vsmall.2c");
        assertThat(loaded.get("2c"))
                .isEqualTo(Map.of(
                        "capabilities",
                        Map.of(
                                "tax", Map.of("provider", "stripe-tax"),
                                "messaging", Map.of("providers", List.of("ses", "twilio")))));
        assertThat(loaded.get("vsmall.2c"))
                .isEqualTo(Map.of(
                        "capabilities",
                        Map.of(
                                "payment",
                                Map.of(
                                        "providers",
                                        List.of("stripe", "paypal"),
                                        "settings",
                                        Map.of("stripe", Map.of("connection", "stripe-vsmall"))))));
        assertThat(loaded.get("self.vsmall.2c")).isEqualTo(Map.of("settings", Map.of("returnAddressId", "1")));
    }

    @Test
    void mergesAlongTheDomainStyleChain() {
        BizConfigRegistry registry =
                new BizConfigRegistry(new SpringBizConfigSource(env()), () -> BizCodeHierarchy.DOMAIN);
        registry.refresh();

        // 子身份没写支付：取 vsmall.2c 的绑定；税取根身份 2c 的
        assertThat(registry.config("dropship.self.vsmall.2c").getStringList("capabilities", "payment", "providers"))
                .containsExactly("stripe", "paypal");
        // provider: x 与 providers: [x] 是同一绑定的两种写法（bmf 合并前归一成列表，platform-spi #105）
        assertThat(registry.config("dropship.self.vsmall.2c").getStringList("capabilities", "tax", "providers"))
                .containsExactly("stripe-tax");
        assertThat(registry.config("dropship.self.vsmall.2c").getStringList("capabilities", "supply", "providers"))
                .containsExactly("cj");
        assertThat(registry.config("self.vsmall.2c").getString("settings", "returnAddressId"))
                .contains("1");
        assertThat(registry.config("vsmall.2c").getStringList("capabilities", "supply", "providers"))
                .isEmpty();
    }

    @Test
    void emptyWhenNothingConfigured() {
        assertThat(new SpringBizConfigSource(new MockEnvironment()).load()).isEmpty();
    }

    @Test
    void rejectsKeysThatAreNeitherIdentitySegmentsNorSections() {
        MockEnvironment env =
                new MockEnvironment().withProperty("shop.biz.identities.vsmall.2c.capabilites.payment", "typo");
        // capabilites（拼错）不是段落名，也不是身份段的嵌套：读到叶子时报错，而不是默默当作身份 capabilites.2c.vsmall
        assertThatThrownBy(() -> new SpringBizConfigSource(env).load())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("capabilites");
    }
}
