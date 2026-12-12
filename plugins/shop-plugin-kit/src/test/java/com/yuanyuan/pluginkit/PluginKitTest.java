package com.yuanyuan.pluginkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PluginKitTest {

    private static CallContext ctx(Map<String, String> settings) {
        return TckCallContexts.of(Map.of(), settings);
    }

    @Test
    void settingsTreatBlankAsMissing() {
        CallContext c = ctx(Map.of(
                "id", "app-1", "blank", "  ", "n", " 42 ", "ms", "2500", "iso", "pt3s", "url", "https://x.test//"));

        assertThat(PluginSettings.nonBlank(c, "blank")).isEmpty();
        assertThat(PluginSettings.nonBlank(c, "id")).contains("app-1");
        assertThat(PluginSettings.present(Optional.of(" "))).isFalse();
        assertThat(PluginSettings.present(Optional.of("v"))).isTrue();
        assertThat(PluginSettings.required(c, "id", "alipay")).isEqualTo("app-1");
        assertThatThrownBy(() -> PluginSettings.required(c, "blank", "alipay"))
                .isInstanceOf(SpiException.class)
                .hasMessage("alipay setting missing: blank")
                .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.AUTH_FAILED));
        assertThat(PluginSettings.longValue(c, "n", 7)).isEqualTo(42);
        assertThat(PluginSettings.longValue(c, "absent", 7)).isEqualTo(7);
        assertThatThrownBy(() -> PluginSettings.longValue(c, "id", 7)).isInstanceOf(NumberFormatException.class);
        assertThat(PluginSettings.duration(c, "ms", Duration.ZERO)).isEqualTo(Duration.ofMillis(2500));
        assertThat(PluginSettings.duration(c, "iso", Duration.ZERO)).isEqualTo(Duration.ofSeconds(3));
        assertThat(PluginSettings.duration(c, "absent", Duration.ofSeconds(9))).isEqualTo(Duration.ofSeconds(9));
        assertThat(PluginSettings.baseUrl(c, "url", "https://d.test")).isEqualTo("https://x.test");
        assertThat(PluginSettings.baseUrl(c, "absent", "https://d.test/")).isEqualTo("https://d.test");
    }

    @Test
    void rsaSignsAndVerifiesAndAcceptsBothKeyFormats() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        String priv = Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded());
        String pubPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(kp.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
        String rsaHeaderPem = "-----BEGIN RSA PRIVATE KEY-----\\n" + priv + "\\n-----END RSA PRIVATE KEY-----";

        var key = RsaSha256.privateKey(priv, "bad private");
        var pub = RsaSha256.publicKey(pubPem, "bad public");
        String sig = RsaSha256.sign(key, "a=1&b=中文");

        assertThat(RsaSha256.verify(pub, "a=1&b=中文", sig)).isTrue();
        assertThat(RsaSha256.verify(pub, "a=2&b=中文", sig)).isFalse();
        assertThat(RsaSha256.verify(pub, "a=1&b=中文", "not base64!")).isFalse();
        assertThat(RsaSha256.verify(pub, "a=1&b=中文", " ")).isFalse();
        assertThat(RsaSha256.sign(RsaSha256.privateKey(rsaHeaderPem, "bad"), "x"))
                .isNotBlank();
        assertThatThrownBy(() -> RsaSha256.privateKey("garbage", "merchant private key is not a PKCS#8 RSA PEM"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("merchant private key is not a PKCS#8 RSA PEM");
        assertThatThrownBy(() -> RsaSha256.publicKey(null, "bad public")).hasMessage("bad public");
    }

    @Test
    void textIsCutByCodePoints() {
        assertThat(PluginText.limitCodePoints(null, 3)).isNull();
        assertThat(PluginText.limitCodePoints("ab", 3)).isEqualTo("ab");
        assertThat(PluginText.limitCodePoints("商品😀名称", 3)).isEqualTo("商品😀");
    }

    @Test
    void digestsCompareInConstantTime() {
        assertThat(PluginDigests.constantTimeEquals("abc", "abc")).isTrue();
        assertThat(PluginDigests.constantTimeEquals("abc", "abd")).isFalse();
        assertThat(PluginDigests.constantTimeEquals(null, "abc")).isFalse();
        assertThat(PluginDigests.constantTimeEquals("abc", null)).isFalse();
    }

    @Test
    void hmacReturnsRawDigestAndBaseUrlStripsWhitespace() {
        // RFC 4231 测试用例 2
        byte[] sig = PluginDigests.hmac(
                "HmacSHA256",
                "Jefe".getBytes(StandardCharsets.UTF_8),
                "what do ya want for nothing?".getBytes(StandardCharsets.UTF_8));
        assertThat(HexFormat.of().formatHex(sig))
                .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
        assertThatThrownBy(() -> PluginDigests.hmac("HmacNope", new byte[] {1}, new byte[0]))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("HmacNope unavailable");
        assertThat(PluginSettings.baseUrl(ctx(Map.of("url", " https://x.test/ ")), "url", "https://d.test"))
                .isEqualTo("https://x.test");
    }
}
