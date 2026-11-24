package com.yuanyuan.b2b.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.domain.SiteStorageException;
import java.time.Clock;
import org.junit.jupiter.api.Test;

/** 站点存储配置：没配端点 = 不可用但不影响启动；配了端点而前缀或密钥为空 = 启动失败（环境前缀防串环境）。 */
class SiteStorageConfigTest {

    private final Clock clock = Clock.systemUTC();

    @Test
    void unconfiguredIsUnavailableNotFatal() {
        for (String endpoint : new String[] {null, "", "  "}) {
            SiteStorage s = B2bStorageConfiguration.create(props(endpoint, "", "", ""), clock);
            assertThat(s.available()).isFalse();
            assertThatThrownBy(() -> s.get("latest.json")).isInstanceOf(SiteStorageException.class);
        }
        // 只给了前缀或桶也算没配
        assertThat(B2bStorageConfiguration.create(props("", "staging/", "a", "b"), clock)
                        .available())
                .isFalse();
    }

    @Test
    void endpointWithoutPrefixFailsStartup() {
        for (String prefix : new String[] {null, "", " ", "/", "a b/", "../x/", "/staging/", "staging//x/"}) {
            assertThatThrownBy(() -> B2bStorageConfiguration.create(
                            props("https://r2.example", prefix, "ak-value", "sk-value"), clock))
                    .as("prefix " + prefix)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("shop.b2b.site-storage.prefix")
                    .hasMessageNotContaining("sk-value");
        }
    }

    @Test
    void endpointWithoutKeysFailsStartup() {
        assertThatThrownBy(() ->
                        B2bStorageConfiguration.create(props("https://r2.example", "staging/", "", "sk-value"), clock))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("sk-value");
        assertThatThrownBy(() ->
                        B2bStorageConfiguration.create(props("https://r2.example", "staging/", "ak-value", ""), clock))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void prefixGetsTrailingSlash() {
        SiteStorage s = B2bStorageConfiguration.create(
                props("http://127.0.0.1:1", "staging/_smoke-1", "ak-value", "sk-value"), clock);
        assertThat(s.available()).isTrue();
        assertThat(s.fullKey("latest.json")).isEqualTo("staging/_smoke-1/latest.json");
    }

    @Test
    void unreachableStorageIsClassifiedWithoutSecrets() {
        SiteStorage s =
                B2bStorageConfiguration.create(props("http://127.0.0.1:1", "staging/", "ak-value", "sk-value"), clock);
        assertThatThrownBy(() -> s.put("latest.json", "application/json", new byte[] {1}))
                .isInstanceOf(SiteStorageException.class)
                .hasNoCause()
                .hasMessageNotContaining("sk-value")
                .hasMessageNotContaining("ak-value")
                .hasMessageNotContaining("127.0.0.1");
    }

    private static SiteStorageProperties props(String endpoint, String prefix, String ak, String sk) {
        return new SiteStorageProperties(endpoint, null, null, prefix, ak, sk);
    }
}
