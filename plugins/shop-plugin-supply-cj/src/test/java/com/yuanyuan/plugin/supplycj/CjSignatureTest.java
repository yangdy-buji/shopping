package com.yuanyuan.plugin.supplycj;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.RawWebhook;
import com.yuanyuan.spi.supply.SupplyReasons;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** Webhook 验签：HMAC-SHA256(原始字节, openId) 的标准 Base64。 */
class CjSignatureTest {

    static final byte[] BODY =
            "{\"messageId\":\"m-1\",\"type\":\"STOCK\",\"params\":{}}".getBytes(StandardCharsets.UTF_8);

    @Test
    void matchesAnIndependentHmacComputation() throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("open-1".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = Base64.getEncoder().encodeToString(mac.doFinal(BODY));
        assertThat(CjSignature.sign(BODY, "open-1")).isEqualTo(expected);
        assertThat(CjSignature.valid(BODY, "open-1", expected)).isTrue();
    }

    @Test
    void oneChangedByteFails() {
        String sign = CjSignature.sign(BODY, "open-1");
        byte[] tampered = BODY.clone();
        tampered[5] ^= 1;
        assertThat(CjSignature.valid(tampered, "open-1", sign)).isFalse();
    }

    @Test
    void anotherKeyFails() {
        assertThat(CjSignature.valid(BODY, "open-2", CjSignature.sign(BODY, "open-1")))
                .isFalse();
        assertThat(CjSignature.valid(BODY, "", CjSignature.sign(BODY, "open-1")))
                .isFalse();
        assertThat(CjSignature.valid(BODY, "open-1", null)).isFalse();
    }

    @Test
    void verifyThroughThePortUsesTheOpenIdCredential() {
        CjSupplierProvider p = new CjSupplierProvider();
        try (CjStubServer stub = new CjStubServer()) {
            var ctx = CjTestContexts.ctx(stub);
            var ok = p.webhooks()
                    .orElseThrow()
                    .verify(
                            ctx,
                            new RawWebhook(
                                    Map.of("sign", CjSignature.sign(BODY, CjStubServer.OPEN_ID)), BODY, Instant.now()));
            assertThat(ok.dedupKey()).isEqualTo("m-1");
            assertThat(ok.topic()).isEqualTo(EventTopic.STOCK);
            SpiException e = catchThrowableOfType(
                    SpiException.class,
                    () -> p.webhooks()
                            .orElseThrow()
                            .verify(
                                    ctx,
                                    new RawWebhook(Map.of("sign", CjSignature.sign(BODY, "x")), BODY, Instant.now())));
            assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
            assertThat(e.reasonCode()).contains(SupplyReasons.WEBHOOK_SIGNATURE_INVALID);
        }
    }
}
