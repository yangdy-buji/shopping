package com.yuanyuan.spi.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TaxModelTest {

    static final Address DENVER = new Address("1 Main St", null, "Denver", "CO", "80202", "US");

    @Test
    void calculationKeepsTheEngineLineOrderAndIsImmutable() {
        Map<String, Money> lines = new LinkedHashMap<>();
        lines.put("B", Money.usd("1.00"));
        lines.put("A", Money.usd("2.00"));
        TaxCalculation c = new TaxCalculation("taxcalc_1", lines, null, null);
        assertThat(c.lineTax().keySet()).containsExactly("B", "A");
        assertThat(c.shippingTax()).isEqualTo(Money.zero());
        assertThatThrownBy(() -> c.lineTax().put("C", Money.zero())).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void requestToStringDoesNotLeakTheStreet() {
        TaxCalculationRequest r = new TaxCalculationRequest(
                "1-CA", "USD", DENVER, null, List.of(new TaxCalculationLine("A", null, Money.usd("1.00"), null)), null);
        assertThat(r.toString())
                .doesNotContain("Main St")
                .doesNotContain("80202")
                .contains("state=CO");
    }

    @Test
    void transactionAndReversalDefaults() {
        TaxTransaction t = new TaxTransaction("tax_1", null, null, null);
        assertThat(t.lines()).isEmpty();
        assertThat(t.shippingAmount()).isEqualTo(Money.zero());
        TaxReversalRequest r = new TaxReversalRequest("tax_1", "R1", "reverse-R1", true, null, null, null);
        assertThat(r.lines()).isEmpty();
        assertThatThrownBy(() -> new TaxReversalRequest("tax_1", "R1", null, true, null, null, null))
                .isInstanceOf(NullPointerException.class);
    }
}
