package com.yuanyuan.spi.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SupportModelTest {

    @Test
    void modelsDoNotLeakPersonalDataInToString() {
        ParsedTicketWebhook w = new ParsedTicketWebhook(
                "e1", "ticket.created", "TICKET_CREATED", "T1", null, "a@b.test", "tok", "S1", false, Instant.EPOCH);
        assertThat(w.toString()).contains("e1", "T1").doesNotContain("a@b.test");
        assertThat(new SidebarRequest("T1", "c@d.test", "tok", "S1").toString())
                .contains("T1")
                .doesNotContain("c@d.test");
        assertThat(new TicketSnapshot("T1", "open", "Where is my order", "e@f.test", "Ann Lee", null, null).toString())
                .doesNotContain("e@f.test", "Ann Lee");
    }

    @Test
    void webhookRequestCopiesItsInputAndPrintsOnlyTheLength() {
        Map<String, String> headers = new HashMap<>(Map.of("x-support-timestamp", "1"));
        byte[] body = "{\"customer_email\":\"a@b.test\"}".getBytes(StandardCharsets.UTF_8);
        WebhookRequest r = new WebhookRequest(headers, body);
        headers.put("x-other", "2");
        body[0] = 'X';
        assertThat(r.headers()).containsOnlyKeys("x-support-timestamp");
        assertThat(r.body()[0]).isEqualTo((byte) '{');
        r.body()[0] = 'Y';
        assertThat(r.body()[0]).isEqualTo((byte) '{');
        assertThat(r.toString()).doesNotContain("a@b.test").contains(body.length + " bytes");
        assertThat(new WebhookRequest(null, null).body()).isEmpty();
    }

    @Test
    void parsedWebhookNeedsAnEventIdATypeAndATime() {
        assertThatThrownBy(() ->
                        new ParsedTicketWebhook(null, "t", null, null, null, null, null, null, false, Instant.EPOCH))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ParsedTicketWebhook("e", "t", null, null, null, null, null, null, false, null))
                .isInstanceOf(NullPointerException.class);
    }
}
