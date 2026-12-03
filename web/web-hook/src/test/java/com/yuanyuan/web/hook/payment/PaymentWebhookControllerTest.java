package com.yuanyuan.web.hook.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.PaymentWebhookApi;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/** 支付回调应答（cn-#32）：渠道要求固定正文时（支付宝 success）回 text/plain 原样正文，重复投递也一样；其余回 JSON 回执。 */
class PaymentWebhookControllerTest {

    final PaymentWebhookApi api = mock(PaymentWebhookApi.class);
    final PaymentWebhookController controller = new PaymentWebhookController(api);

    @Test
    void aRequiredAckBodyIsReturnedAsPlainTextEvenForDuplicates() {
        byte[] body = "a=1".getBytes();
        when(api.receive(eq("alipay"), eq("alipay-main"), any(), eq(body)))
                .thenReturn(new PaymentWebhookApi.WebhookAck("alipay", "T1:TRADE_SUCCESS", "DUPLICATE", "success"));

        ResponseEntity<?> r = controller.receive("alipay", "alipay-main", body, new MockHttpServletRequest());

        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(r.getHeaders().getContentType()).isEqualTo(MediaType.TEXT_PLAIN);
        assertThat(r.getBody()).isEqualTo("success");
    }

    @Test
    void otherwiseAJsonReceipt() {
        when(api.receive(eq("wechatpay"), eq("wechatpay-main"), any(), any()))
                .thenReturn(new PaymentWebhookApi.WebhookAck("wechatpay", "EV-1", "PUBLISHED"));

        ResponseEntity<?> r = controller.receive("wechatpay", "wechatpay-main", null, new MockHttpServletRequest());

        assertThat(r.getBody()).isEqualTo(new PaymentWebhookController.Ack(true, "PUBLISHED"));
    }
}
