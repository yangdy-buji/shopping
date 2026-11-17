package com.yuanyuan.channel.payment.application;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.spi.runtime.config.ConnectionSettings;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * 切换安全的不变式「同一外部账号」（平台 SPI 计划 M5 步骤 7）：启动时比较旧配置（{@code shop.channel.stripe.*}、{@code shop.channel.paypal.*}，
 * 旧实现读）与支付默认连接（接入包读）的密钥与账号标识的 SHA-256。不一致时 local / test 只告警，其余环境（dev、staging、prod）启动失败——
 * 两套实现收款到不同账号，切换时在途支付与退款会找不到对象。日志只写不一致的项名，不写值或摘要。
 */
@Component
class PaymentCutoverConsistencyCheck implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(PaymentCutoverConsistencyCheck.class);

    private final Environment env;
    private final SpiConnections connections;
    private final CredentialRefs refs;

    PaymentCutoverConsistencyCheck(Environment env, SpiConnections spiConnections) {
        this.env = env;
        this.connections = spiConnections;
        this.refs = new CredentialRefs(env::getProperty);
    }

    @Override
    public void afterPropertiesSet() {
        List<String> mismatches = mismatches();
        if (mismatches.isEmpty()) {
            return;
        }
        String msg = "payment cutover: legacy configuration and SPI connection differ for " + mismatches
                + " (both implementations must use the same external account)";
        if (env.acceptsProfiles(Profiles.of("local", "test"))) {
            log.warn(msg);
            return;
        }
        throw new IllegalStateException(msg);
    }

    List<String> mismatches() {
        List<String> out = new ArrayList<>();
        String stripe = connections.defaultConnectionId(PaymentConnectionResolver.CAPABILITY, "stripe");
        compare(out, "stripe.api-key", env.getProperty("shop.channel.stripe.api-key"), credential(stripe, "apiKey"));
        compare(
                out,
                "stripe.webhook-secret",
                env.getProperty("shop.channel.stripe.webhook-secret"),
                credential(stripe, "webhookSecret"));
        String paypal = connections.defaultConnectionId(PaymentConnectionResolver.CAPABILITY, "paypal");
        compare(
                out,
                "paypal.client-id",
                env.getProperty("shop.channel.paypal.client-id"),
                connections.find(paypal).map(c -> c.settings().get("client-id")).orElse(null));
        compare(
                out,
                "paypal.client-secret",
                env.getProperty("shop.channel.paypal.client-secret"),
                credential(paypal, "clientSecret"));
        compare(
                out,
                "paypal.webhook-id",
                env.getProperty("shop.channel.paypal.webhook-id"),
                credential(paypal, "webhookId"));
        return out;
    }

    private String credential(String connectionId, String name) {
        Optional<ConnectionSettings> c = connections.find(connectionId);
        if (c.isEmpty()) {
            return null;
        }
        String ref = c.get().credentials().getOrDefault(name, c.get().credentialRef());
        return refs.resolve(ref).orElse(null);
    }

    private static void compare(List<String> out, String name, String legacy, String spi) {
        if (!Objects.equals(digest(legacy), digest(spi))) {
            out.add(name);
        }
    }

    private static String digest(String v) {
        return v == null || v.isBlank() ? "" : Hashes.sha256Hex(v);
    }
}
