package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class B2bFieldsTest {

    @Test
    void singleLineFieldsLoseLineBreaksAndHiddenCharacters() {
        assertThat(B2bFields.line("company", " Acme\r\nBcc: x\u202e\u0000 Ltd ", 160, true))
                .isEqualTo("Acme Bcc: x Ltd");
        assertThat(B2bFields.line("phone", "   ", 40, false)).isNull();
    }

    @Test
    void multiLineFieldsKeepLineBreaksOnly() {
        assertThat(B2bFields.text("message", "a\r\nb\u0007\tc\r", 4000, true)).isEqualTo("a\nb\tc");
    }

    @Test
    void tooLongOrMissingFieldsAreNamedWithoutTheirContent() {
        assertThatThrownBy(() -> B2bFields.line("contactName", "x".repeat(81), 80, true))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT);
                    assertThat(e.details()).containsEntry("field", "contactName");
                    assertThat(e.getMessage()).contains("contactName").doesNotContain("xxx");
                });
        assertThatThrownBy(() -> B2bFields.text("message", "  ", 4000, true)).isInstanceOf(BizException.class);
    }

    @Test
    void emailsAreNormalised() {
        assertThat(B2bFields.email("  Jane.Doe+B2B@Acme-Gifts.CO.uk ")).isEqualTo("jane.doe+b2b@acme-gifts.co.uk");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "jane",
                "jane@acme",
                "jane@acme.com,bob@acme.com",
                "Jane <jane@acme.com>",
                "jane@acme.com\r\nBcc: bob@acme.com",
                "jane@-acme.com",
                "jané@acme.com"
            })
    void onlyOneBareAddressIsAccepted(String email) {
        assertThatThrownBy(() -> B2bFields.email(email)).isInstanceOf(BizException.class);
    }
}
