package com.yuanyuan.channel.tax.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.tax.api.InvoiceChannelApi.IssueInvoiceCommand;
import com.yuanyuan.channel.tax.api.InvoiceChannelApi.Line;
import com.yuanyuan.channel.tax.api.InvoiceChannelApi.RedInvoiceCommand;
import com.yuanyuan.channel.tax.api.InvoiceChannelApi.Submission.Result;
import com.yuanyuan.channel.tax.api.InvoiceChannelApi.Title;
import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.invoice.InvoiceIssueRequest;
import com.yuanyuan.spi.invoice.InvoiceKind;
import com.yuanyuan.spi.invoice.InvoiceResult;
import com.yuanyuan.spi.invoice.InvoiceStatus;
import com.yuanyuan.spi.invoice.InvoiceTitle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;

class InvoiceChannelServiceTest {

    static final Currency CNY = Currency.getInstance("CNY");

    static IssueInvoiceCommand command(String requestNo, Title title, boolean special) {
        return new IssueInvoiceCommand(
                requestNo,
                special,
                title,
                List.of(new Line(
                        "保温杯",
                        "1070101010100000000",
                        null,
                        "个",
                        BigDecimal.ONE,
                        Money.of("113.00", CNY),
                        new BigDecimal("0.13"),
                        Money.of("13.00", CNY))),
                null,
                Instant.parse("2026-12-03T02:00:00Z"));
    }

    @Test
    void commandMapsToTheContract() {
        Title company = new Title(true, "某某科技有限公司", "91330100MA2TEST123", null, null, null, null, "13800001111", null);
        InvoiceIssueRequest r = InvoiceChannelService.toContract(command("INV-1", company, true));
        assertThat(r.kind()).isEqualTo(InvoiceKind.DIGITAL_SPECIAL);
        assertThat(r.buyer().type()).isEqualTo(InvoiceTitle.Type.COMPANY);
        assertThat(r.buyer().taxNo()).isEqualTo("91330100MA2TEST123");
        assertThat(r.totalTax()).isEqualTo(Money.of("13.00", CNY));
        assertThat(command("INV-1", company, true).toString())
                .doesNotContain("某某科技")
                .doesNotContain("91330100MA2TEST123")
                .doesNotContain("13800001111");
    }

    @Test
    void invalidCommandsAreRejectedWithoutCallingTheProvider() {
        InvoiceChannelService service = new InvoiceChannelService(null, "vsshop.2c");
        Title noTaxNo = new Title(true, "某某公司", null, null, null, null, null, null, null);
        var issued = service.issue(command("INV-2", noTaxNo, false));
        assertThat(issued.result()).isEqualTo(Result.REJECTED);
        assertThat(issued.reasonCode()).isEqualTo(InvoiceChannelService.REQUEST_INVALID);
        var red = service.red(new RedInvoiceCommand("INV-2R", "INV-2", "2644", "NO_SUCH_REASON", Instant.now()));
        assertThat(red.result()).isEqualTo(Result.REJECTED);
    }

    @Test
    void spiErrorsMapToSubmissionResults() {
        assertThat(InvoiceChannelService.result(SpiException.retryable("x"))).isEqualTo(Result.RETRY);
        assertThat(InvoiceChannelService.result(SpiException.notSent("breaker open")))
                .isEqualTo(Result.RETRY);
        assertThat(InvoiceChannelService.result(SpiException.authFailed("x"))).isEqualTo(Result.RETRY);
        assertThat(InvoiceChannelService.result(SpiException.rateLimited("x", null)))
                .isEqualTo(Result.RETRY);
        assertThat(InvoiceChannelService.result(SpiException.unknownOutcome("timeout", null)))
                .isEqualTo(Result.UNKNOWN);
        assertThat(InvoiceChannelService.result(SpiException.unsupported("invoice red")))
                .isEqualTo(Result.UNSUPPORTED);
        assertThat(InvoiceChannelService.result(SpiException.invalidRequest("x")))
                .isEqualTo(Result.REJECTED);
    }

    @Test
    void resultMapsToTheView() {
        var v = InvoiceChannelService.view(new InvoiceResult(
                "INV-3",
                "S1",
                InvoiceStatus.ISSUED,
                "26440000000012345678",
                Instant.parse("2026-12-03T02:00:00Z"),
                Money.of("113.00", CNY),
                Money.of("13.00", CNY),
                "https://a/b.pdf",
                null,
                null));
        assertThat(v.status()).isEqualTo("ISSUED");
        assertThat(v.invoiceNo()).isEqualTo("26440000000012345678");
        assertThat(v.total()).isEqualTo(Money.of("113.00", CNY));
    }

    /** 全局 review 2026-12-19 C-05：只有“没绑定 / 不支持”才算不支持红冲；熔断、并发上限等暂时性失败按支持处理。 */
    @Test
    @SuppressWarnings("unchecked")
    void redCapabilityCheckTreatsTransientFailuresAsSupported() {
        com.yuanyuan.spi.runtime.SpiInvoker invoker = org.mockito.Mockito.mock(
                com.yuanyuan.spi.runtime.SpiInvoker.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        InvoiceChannelService service = new InvoiceChannelService(invoker, "vsshop.2c");
        var call = org.mockito.Mockito.when(invoker.provider(
                        org.mockito.ArgumentMatchers.eq(com.yuanyuan.spi.invoice.InvoiceProvider.class),
                        org.mockito.ArgumentMatchers.any())
                .call(org.mockito.ArgumentMatchers.any(java.util.function.BiFunction.class)));
        call.thenThrow(SpiException.notSent("breaker open"))
                .thenThrow(SpiException.retryable("x"))
                .thenThrow(SpiException.unsupported("no binding"))
                .thenReturn(true)
                .thenReturn(false);
        assertThat(service.redSupported()).isTrue();
        assertThat(service.redSupported()).isTrue();
        assertThat(service.redSupported()).isFalse();
        assertThat(service.redSupported()).isTrue();
        assertThat(service.redSupported()).isFalse();
    }
}
