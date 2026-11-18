package com.yuanyuan.plugin.logisticseasypost;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** EasyPost webhook 验签（迭代 4 安全自查：空密钥一律拒绝、篡改与大小写）。平台 SPI 计划 M3：随类从 channel-logistics 搬来，断言不变。 */
class EasyPostSignatureTest {

    static final byte[] BODY = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    void verifiesAndRejects() {
        String sig = EasyPostSignature.sign("secret", BODY);
        assertThat(EasyPostSignature.verify("secret", sig, BODY)).isTrue();
        assertThat(EasyPostSignature.verify(
                        "secret", sig.toUpperCase().replace("HMAC-SHA256-HEX=", "HMAC-SHA256-HEX="), BODY))
                .isTrue();
        assertThat(EasyPostSignature.verify("other", sig, BODY)).isFalse();
        assertThat(EasyPostSignature.verify("secret", sig, "{\"id\":\"evt_2\"}".getBytes(StandardCharsets.UTF_8)))
                .isFalse();
        assertThat(EasyPostSignature.verify("secret", null, BODY)).isFalse();
        assertThat(EasyPostSignature.verify("secret", sig, null)).isFalse();
        // 未配置密钥：即使攻击者按空密钥签名也拒绝
        assertThat(EasyPostSignature.verify("", EasyPostSignature.sign(" ", BODY), BODY))
                .isFalse();
        assertThat(EasyPostSignature.verify(null, sig, BODY)).isFalse();
    }
}
