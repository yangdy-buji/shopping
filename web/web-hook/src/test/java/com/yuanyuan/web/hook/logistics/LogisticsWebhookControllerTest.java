package com.yuanyuan.web.hook.logistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.LogisticsWebhookApi;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/** 物流推送应答（cn-#33）：供应商要求的应答正文（快递鸟 JSON）按其内容类型原样回，重复投递也一样；其余回平台 JSON 回执。 */
class LogisticsWebhookControllerTest {

    final LogisticsWebhookApi api = mock(LogisticsWebhookApi.class);
    final LogisticsWebhookController controller = new LogisticsWebhookController(api);

    @Test
    void aRequiredAckBodyIsReturnedAsIsEvenForDuplicates() {
        String ack =
                "{\"EBusinessID\":\"1237100\",\"UpdateTime\":\"2026-12-03 10:00:00\",\"Success\":true,\"Reason\":\"\"}";
        when(api.receive(eq("kdniao"), eq("kdniao-sf"), any(), any()))
                .thenReturn(
                        new LogisticsWebhookApi.WebhookAck("kdniao", "SF:1:abc", "DUPLICATE", ack, "application/json"));

        ResponseEntity<?> r = controller.receive("kdniao", "kdniao-sf", "x=1".getBytes(), new MockHttpServletRequest());

        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(r.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(r.getBody()).isEqualTo(ack);
    }

    @Test
    void ackWithoutContentTypeIsPlainText() {
        when(api.receive(eq("x"), eq("x-main"), any(), any()))
                .thenReturn(new LogisticsWebhookApi.WebhookAck("x", "E1", "IGNORED", "ok", null));

        ResponseEntity<?> r = controller.receive("x", "x-main", null, new MockHttpServletRequest());

        assertThat(r.getHeaders().getContentType()).isEqualTo(MediaType.TEXT_PLAIN);
        assertThat(r.getBody()).isEqualTo("ok");
    }

    @Test
    void otherwiseTheJsonReceipt() {
        when(api.receive(eq("easypost"), any(), any()))
                .thenReturn(new LogisticsWebhookApi.WebhookAck("easypost", "evt_1", "PUBLISHED"));

        ResponseEntity<?> r = controller.receive("EasyPost", null, new MockHttpServletRequest());

        assertThat(r.getBody()).isEqualTo(new LogisticsWebhookController.Ack(true, "PUBLISHED"));
    }

    @Test
    void thePathKeyIsPassedOnAndAHeaderOfTheSameNameIsNot() {
        when(api.receive(eq("sf"), eq("sf-open"), any(), any()))
                .thenReturn(new LogisticsWebhookApi.WebhookAck("sf", "E1", "PUBLISHED"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Webhook-Path-Token", "forged");

        String last = "k".repeat(24);
        io.opentelemetry.api.trace.Span span =
                org.mockito.Mockito.mock(io.opentelemetry.api.trace.Span.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        try (var scope = span.makeCurrent()) {
            controller.receive("sf", "sf-open", last, null, request);
        }
        org.mockito.Mockito.verify(span).setAttribute("url.path", "/webhooks/logistics/sf/sf-open/***");
        controller.receive("sf", "sf-open", (byte[]) null, request);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Map<String, String>> headers =
                org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        org.mockito.Mockito.verify(api, org.mockito.Mockito.times(2))
                .receive(eq("sf"), eq("sf-open"), headers.capture(), any());
        assertThat(headers.getAllValues().get(0)).containsEntry(LogisticsWebhookApi.PATH_TOKEN_HEADER, last);
        assertThat(headers.getAllValues().get(1)).doesNotContainKey(LogisticsWebhookApi.PATH_TOKEN_HEADER);
    }
}
