package com.yuanyuan.spi.invoice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiContract;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;

class InvoiceContractTest {

    static final Currency CNY = Currency.getInstance("CNY");

    static InvoiceLine line(String amount, String tax) {
        return new InvoiceLine(
                "保温杯",
                "1070101010100000000",
                "500ml",
                "个",
                new BigDecimal("2"),
                Money.of(amount, CNY),
                new BigDecimal("0.13"),
                Money.of(tax, CNY));
    }

    @Test
    void contractIsVersionOneOfInvoice() {
        SpiContract c = InvoiceProvider.class.getAnnotation(SpiContract.class);
        assertThat(c.capability()).isEqualTo("invoice");
        assertThat(c.version()).isEqualTo("1.0");
    }

    @Test
    void titleChecksTaxNumberAndHidesPersonalData() {
        InvoiceTitle company = InvoiceTitle.company("某某科技有限公司", "91330100MA2TEST123", "13800001234", "a@b.cn");
        assertThat(company.toString())
                .doesNotContain("某某科技")
                .doesNotContain("91330100MA2TEST123")
                .doesNotContain("13800001234")
                .doesNotContain("a@b.cn");
        assertThat(InvoiceTitle.personal("张三", null, null).toString()).doesNotContain("张三");
        assertThatThrownBy(() -> InvoiceTitle.company("某某公司", "123", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvoiceTitle(
                        InvoiceTitle.Type.PERSONAL, "张三", "91330100MA2TEST123", null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void lineNeedsNineteenDigitCodeAndTaxWithinAmount() {
        assertThat(line("113.00", "13.00").amountExcludingTax()).isEqualTo(Money.of("100.00", CNY));
        assertThatThrownBy(() -> new InvoiceLine(
                        "杯",
                        "SHIPPING",
                        null,
                        null,
                        BigDecimal.ONE,
                        Money.of("1.00", CNY),
                        BigDecimal.ZERO,
                        Money.of("0.00", CNY)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> line("1.00", "2.00")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> line("0.00", "0.00")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requestTotalsLinesAndHidesTheBuyer() {
        InvoiceIssueRequest r = new InvoiceIssueRequest(
                "INV-1",
                InvoiceKind.DIGITAL_ORDINARY,
                InvoiceTitle.personal("张三", "13800001234", null),
                List.of(line("113.00", "13.00"), line("11.30", "1.30")),
                null,
                Instant.parse("2026-12-03T00:00:00Z"));
        assertThat(r.total()).isEqualTo(Money.of("124.30", CNY));
        assertThat(r.totalTax()).isEqualTo(Money.of("14.30", CNY));
        assertThat(r.toString()).doesNotContain("张三").doesNotContain("13800001234");
        assertThatThrownBy(() -> new InvoiceIssueRequest(
                        "bad no!", InvoiceKind.DIGITAL_ORDINARY, r.buyer(), r.lines(), null, r.requestedAt()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvoiceIssueRequest(
                        "INV-2", InvoiceKind.DIGITAL_SPECIAL, r.buyer(), r.lines(), null, r.requestedAt()))
                .as("special invoices need a company title")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvoiceIssueRequest(
                        "INV-3", InvoiceKind.DIGITAL_ORDINARY, r.buyer(), List.of(), null, r.requestedAt()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void issuedResultHasANumber() {
        assertThat(InvoiceResult.processing("INV-1", "S1").status().terminal()).isFalse();
        assertThatThrownBy(() -> new InvoiceResult(
                        "INV-1", "S1", InvoiceStatus.ISSUED, null, null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
