package com.yuanyuan.web.hook;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class WebhookRequestsTest {

    @Test
    void headerNamesAreLowerCasedAndMissingBodyIsEmpty() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader("Stripe-Signature", "t=1,v1=abc");
        r.addHeader("X-Hmac-Signature", "hmac");
        assertThat(WebhookRequests.headers(r))
                .containsEntry("stripe-signature", "t=1,v1=abc")
                .containsEntry("x-hmac-signature", "hmac");
        assertThat(WebhookRequests.body(null)).isEmpty();
        byte[] raw = {1, 2};
        assertThat(WebhookRequests.body(raw)).isSameAs(raw);
    }
}
