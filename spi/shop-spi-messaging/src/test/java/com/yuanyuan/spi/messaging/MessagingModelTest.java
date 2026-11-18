package com.yuanyuan.spi.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.SpiContract;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MessagingModelTest {

    @Test
    void emailToStringHidesTheAddressSubjectBodyAndHeaderValues() {
        EmailMessage m = new EmailMessage(
                "Jane <jane@example.com>",
                "Your code 123456",
                "secret body",
                "<p>secret html</p>",
                Map.of("List-Unsubscribe", "<https://x.test/u?token=tok>"),
                true);
        assertThat(m.toString())
                .doesNotContain("jane")
                .doesNotContain("123456")
                .doesNotContain("secret")
                .doesNotContain("token")
                .contains("List-Unsubscribe")
                .contains("promotional=true");
    }

    @Test
    void smsToStringHidesTheNumberAndBody() {
        assertThat(new SmsMessage("+14155550100", "code 123456", false).toString())
                .doesNotContain("4155550100")
                .doesNotContain("123456");
    }

    @Test
    void emailDefaultsAndRequiredFields() {
        EmailMessage m = new EmailMessage("a@example.com", null, "b", null, null, false);
        assertThat(m.headers()).isEmpty();
        assertThatThrownBy(() -> m.headers().put("X", "y")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new EmailMessage(null, "s", "b", null, null, false))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EmailMessage("a@example.com", "s", null, null, null, false))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void outcomes() {
        SendOutcome accepted = new SendOutcome.Accepted("<id@x>");
        SendOutcome rejected = new SendOutcome.Rejected(MessagingReasons.REJECTED, null);
        assertThat(accepted).isInstanceOf(SendOutcome.Accepted.class);
        assertThat(((SendOutcome.Rejected) rejected).detail()).isEmpty();
        assertThatThrownBy(() -> new SendOutcome.Rejected(null, "x")).isInstanceOf(NullPointerException.class);
    }

    @Test
    void contractDeclaresCapabilityAndVersion() {
        SpiContract spec = MessagingProvider.class.getAnnotation(SpiContract.class);
        assertThat(spec.capability()).isEqualTo("messaging");
        assertThat(spec.version()).isEqualTo("1.0");
    }
}
