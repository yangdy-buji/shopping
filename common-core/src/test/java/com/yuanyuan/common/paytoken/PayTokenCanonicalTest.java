package com.yuanyuan.common.paytoken;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 签名规范化顺序是签发方与支付共用的契约，顺序或格式变化会让已签发的令牌全部验签失败。 */
class PayTokenCanonicalTest {

    @Test
    void payableTokenCanonicalOrderIsStable() {
        PayableToken t = new PayableToken(
                "P1001",
                PayerType.BUYER,
                42L,
                Money.usd("109.59"),
                "NORMAL",
                Instant.parse("2026-11-23T10:15:00Z"),
                Instant.parse("2026-11-23T10:00:00Z"),
                "sig");
        assertThat(t.canonicalPayload())
                .isEqualTo("P1001|BUYER|42|109.59|USD|NORMAL|2026-11-23T10:15:00Z|2026-11-23T10:00:00Z");
    }

    @Test
    void riskTicketCanonicalTreatsNullReasonAsEmpty() {
        RiskTicket t =
                new RiskTicket("P1001", "T1", "hash", "ALLOW", null, Instant.parse("2026-11-23T10:05:00Z"), "sig");
        assertThat(t.canonicalPayload()).isEqualTo("P1001|T1|hash|ALLOW||2026-11-23T10:05:00Z");
    }
}
