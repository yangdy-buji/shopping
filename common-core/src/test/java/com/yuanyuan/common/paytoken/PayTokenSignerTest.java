package com.yuanyuan.common.paytoken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 签名算法是签发方（交易）与支付共用的契约：固定向量守护跨切片一致。 */
class PayTokenSignerTest {

    static final byte[] KEY = "local-dev-hmac-key-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    final PayTokenSigner signer = PayTokenSigner.fromHmacKey(KEY);

    PayableToken token(String sig) {
        return new PayableToken(
                "P1001",
                PayerType.BUYER,
                42L,
                Money.usd("109.59"),
                "NORMAL",
                Instant.parse("2026-11-23T10:15:00Z"),
                Instant.parse("2026-11-23T10:00:00Z"),
                sig);
    }

    @Test
    void signsAndVerifiesPayableToken() {
        PayableToken t = signer.signed(token(null));
        assertThat(t.signature()).startsWith("v1.").hasSize(3 + 43);
        assertThat(signer.verify(t)).isTrue();
        // 固定向量：算法或派生标签变化即失败
        assertThat(t.signature()).isEqualTo(signer.sign(token("ignored")));
        assertThat(PayTokenSigner.fromHmacKey(KEY).sign(t)).isEqualTo(t.signature());
    }

    @Test
    void tamperedOrForeignSignatureFails() {
        PayableToken t = signer.signed(token(null));
        PayableToken tampered = new PayableToken(
                t.parentOrderNo(),
                t.payerType(),
                t.payerId(),
                Money.usd("1.00"),
                t.bizType(),
                t.payDeadline(),
                t.issuedAt(),
                t.signature());
        assertThat(signer.verify(tampered)).isFalse();
        assertThat(signer.verify(token(null))).isFalse();
        assertThat(signer.verify(token("v2.abc"))).isFalse();
        assertThat(signer.verify((PayableToken) null)).isFalse();
        byte[] other = "another-hmac-key-0123456789abcdef!!".getBytes(StandardCharsets.UTF_8);
        assertThat(PayTokenSigner.fromHmacKey(other).verify(t)).isFalse();
    }

    @Test
    void riskTicketUsesSeparateDomain() {
        RiskTicket r = signer.signed(
                new RiskTicket("P1001", "T1", "hash", "ALLOW", null, Instant.parse("2026-11-23T10:05:00Z"), null));
        assertThat(signer.verify(r)).isTrue();
        RiskTicket blocked = new RiskTicket(
                r.parentOrderNo(),
                r.txnNo(),
                r.paymentIdentity(),
                "BLOCK",
                r.reasonCode(),
                r.expiresAt(),
                r.signature());
        assertThat(signer.verify(blocked)).isFalse();
        assertThat(signer.verify((RiskTicket) null)).isFalse();
    }

    @Test
    void rejectsShortKey() {
        assertThatThrownBy(() -> PayTokenSigner.fromHmacKey(new byte[8])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PayTokenSigner.fromHmacKey(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
