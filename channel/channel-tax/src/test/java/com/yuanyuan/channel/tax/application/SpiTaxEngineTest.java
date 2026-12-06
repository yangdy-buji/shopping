package com.yuanyuan.channel.tax.application;

import static com.yuanyuan.channel.tax.TaxFixtures.DENVER;
import static com.yuanyuan.channel.tax.TaxFixtures.caGroup;
import static com.yuanyuan.channel.tax.TaxFixtures.request;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.tax.TaxCalculationLine;
import com.yuanyuan.spi.tax.TaxCalculationRequest;
import com.yuanyuan.spi.tax.TaxReasons;
import org.junit.jupiter.api.Test;

/** 平台侧适配（平台 SPI 计划 M4）：契约异常 → 平台引擎异常的对应表、平台 DTO → 契约模型（应税金额在平台扣优惠）。 */
class SpiTaxEngineTest {

    static TaxEngineException t(SpiException e) {
        return SpiTaxEngine.translate(e);
    }

    @Test
    void engineErrorTableMatchesTheOldStatusBits() {
        // 运行时没发出（熔断打开）：不可用、故障，原因 circuit_open
        TaxEngineException open = t(SpiException.notSent("circuit breaker stripe-tax is open"));
        assertThat(open.unavailable()).isTrue();
        assertThat(open.outage()).isTrue();
        assertThat(open.reason()).isEqualTo(TaxEngineException.CIRCUIT_OPEN);
        // 网络、超时、限流、鉴权、包不可用：不可用、故障
        for (SpiException e : new SpiException[] {
            SpiException.retryable("x"),
            SpiException.unknownOutcome("x", null),
            SpiException.rateLimited("x", null),
            SpiException.authFailed("x"),
            SpiException.unsupported("tax")
        }) {
            assertThat(t(e).unavailable()).as(e.kind().name()).isTrue();
            assertThat(t(e).outage()).as(e.kind().name()).isTrue();
        }
        // 响应不一致：不可用但不是故障（不冷却、不计熔断）
        TaxEngineException inconsistent =
                t(SpiException.invalidRequest(TaxReasons.INCONSISTENT_RESPONSE, "line references do not match"));
        assertThat(inconsistent.unavailable()).isTrue();
        assertThat(inconsistent.outage()).isFalse();
        assertThat(inconsistent.reason()).isEqualTo("inconsistent_response");
        // 地址无法定位
        TaxEngineException address = t(SpiException.businessRejected(TaxReasons.ADDRESS_INVALID, "x"));
        assertThat(address.addressInvalid()).isTrue();
        assertThat(address.unavailable()).isFalse();
        // 计算过期、其余 4xx：请求被拒（提交报计算过期，冲回报不符）
        for (SpiException e : new SpiException[] {
            SpiException.invalidRequest(TaxReasons.NOT_FOUND, "x"), SpiException.invalidRequest("bad")
        }) {
            assertThat(t(e).kind()).isEqualTo(TaxEngineException.Kind.REJECTED);
            assertThat(t(e).unavailable()).isFalse();
            assertThat(t(e).addressInvalid()).isFalse();
        }
    }

    @Test
    void engineRequestCarriesTaxableAmountsAndOneShipFrom() {
        TaxCalculationRequest r = SpiTaxEngine.toContract(request(DENVER, caGroup()), caGroup());
        assertThat(r.groupKey()).isEqualTo("1-CA");
        assertThat(r.lines())
                .extracting(TaxCalculationLine::lineRef, TaxCalculationLine::amount)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("A", Money.usd("74.28")),
                        org.assertj.core.groups.Tuple.tuple("B", Money.usd("27.86"))); // 30.00 − 2.14
        assertThat(r.shipFrom().postalCode()).isEqualTo("91761");
        assertThat(r.shipTo().state()).isEqualTo("CO");
        assertThat(r.shipping()).isEqualTo(Money.usd("6.50"));
    }

    @Test
    void reversalKeyChangesWithTheTransactionBeingReversed() {
        // 改地址重新提交后，退款冲回改冲新交易：键必须不同，否则 Stripe 以 idempotency_error 拒绝 24 小时
        assertThat(SpiTaxEngine.reversalKey("RF1", "tax_old")).isEqualTo("reverse-RF1-tax_old");
        assertThat(SpiTaxEngine.reversalKey("RF1", "tax_new")).isNotEqualTo(SpiTaxEngine.reversalKey("RF1", "tax_old"));
        assertThat(SpiTaxEngine.reversalKey("RF1", "tax_old")).isEqualTo(SpiTaxEngine.reversalKey("RF1", "tax_old"));
    }
}
