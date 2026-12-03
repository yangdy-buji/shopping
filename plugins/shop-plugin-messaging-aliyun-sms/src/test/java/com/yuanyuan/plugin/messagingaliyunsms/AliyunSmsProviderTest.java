package com.yuanyuan.plugin.messagingaliyunsms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.SendOutcome;
import com.yuanyuan.spi.messaging.SmsMessage;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AliyunSmsProviderTest {

    private final TaxStubServer stub = new TaxStubServer();
    private final AliyunSmsProvider provider =
            new AliyunSmsProvider(Clock.fixed(Instant.parse("2026-12-03T03:00:00.123Z"), ZoneOffset.UTC));

    @AfterEach
    void stop() {
        stub.close();
    }

    private Map<String, String> settings() {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("endpoint", stub.baseUrl());
        s.put("sign-name", "vsshop");
        s.put("templates", "AUTH_OTP:SMS_123456, BAD:not a code,ORDER_SHIPPED:SMS_654321");
        return s;
    }

    private SendOutcome send(SmsMessage m) {
        return provider.sms()
                .orElseThrow()
                .send(TckCallContexts.of(Map.of("accessKeyId", "kid", "accessKeySecret", "ksecret"), settings()), m);
    }

    private static Map<String, String> form(String body) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String kv : body.split("&")) {
            int i = kv.indexOf('=');
            out.put(
                    URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                    URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    @Test
    void sendsASignedTemplateRequest() {
        stub.respondWith(r -> Response.json(200, "{\"Code\":\"OK\",\"BizId\":\"biz-1\",\"RequestId\":\"r\"}"));
        SendOutcome out =
                send(new SmsMessage("+8613800138000", "您的验证码 123456", false, "AUTH_OTP", Map.of("code", "123456")));
        assertThat(out).isEqualTo(new SendOutcome.Accepted("biz-1"));

        Request r = stub.requests().getFirst();
        assertThat(r.method()).isEqualTo("POST");
        Map<String, String> p = form(r.body());
        assertThat(p)
                .containsEntry("Action", "SendSms")
                .containsEntry("Version", "2017-05-25")
                .containsEntry("PhoneNumbers", "13800138000")
                .containsEntry("SignName", "vsshop")
                .containsEntry("TemplateCode", "SMS_123456")
                .containsEntry("RegionId", "cn-hangzhou")
                .containsEntry("AccessKeyId", "kid")
                .containsEntry("Timestamp", "2026-12-03T03:00:00Z");
        assertThat(JsonMapper.builder()
                        .build()
                        .readTree(p.get("TemplateParam"))
                        .get("code")
                        .asString())
                .isEqualTo("123456");
        // 服务端用同一算法复算签名
        String signature = p.remove("Signature");
        assertThat(signature).isEqualTo(AliyunRpcSigner.sign("POST", p, "ksecret"));
    }

    @Test
    void noTemplateOrNonE164IsATerminalRejectionWithoutCallingAliyun() {
        stub.respondWith(r -> Response.json(200, "{\"Code\":\"OK\",\"BizId\":\"x\"}"));
        assertThat(send(new SmsMessage("+8613800138000", "body", false, "UNKNOWN", Map.of())))
                .isInstanceOf(SendOutcome.Rejected.class);
        assertThat(send(new SmsMessage("+8613800138000", "free text only", false)))
                .isInstanceOf(SendOutcome.Rejected.class);
        assertThat(send(new SmsMessage("13800138000", "body", false, "AUTH_OTP", Map.of())))
                .isInstanceOf(SendOutcome.Rejected.class);
        assertThat(stub.requests()).isEmpty();
    }

    @Test
    void phoneNumberFormats() {
        assertThat(AliyunSmsProvider.phoneNumbers("+8613800138000")).isEqualTo("13800138000");
        assertThat(AliyunSmsProvider.phoneNumbers("+85291234567")).isEqualTo("85291234567");
        assertThat(AliyunSmsProvider.phoneNumbers("+14155550100")).isEqualTo("14155550100");
        assertThat(AliyunSmsProvider.phoneNumbers("+8612800138000")).isNull();
        assertThat(AliyunSmsProvider.phoneNumbers("+86 138")).isNull();
        assertThat(AliyunSmsProvider.phoneNumbers(null)).isNull();
    }

    @Test
    void errorCodesAreClassified() {
        assertThat(AliyunSmsProvider.classify(200, "isv.BUSINESS_LIMIT_CONTROL"))
                .isInstanceOf(SendOutcome.Rejected.class);
        assertThat(AliyunSmsProvider.classify(200, "isv.SMS_TEMPLATE_ILLEGAL"))
                .isInstanceOf(SendOutcome.Rejected.class);
        assertThat(AliyunSmsProvider.classify(400, "MissingPhoneNumbers")).isInstanceOf(SendOutcome.Rejected.class);
        assertThat(kind(200, "isv.AMOUNT_NOT_ENOUGH")).isEqualTo(SpiException.Kind.QUOTA_EXHAUSTED);
        assertThat(kind(200, "isv.ACCOUNT_ABNORMAL")).isEqualTo(SpiException.Kind.ACCOUNT_SUSPENDED);
        assertThat(kind(403, "Forbidden.RAM")).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(kind(400, "SignatureDoesNotMatch")).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(kind(200, "isp.SYSTEM_ERROR")).isEqualTo(SpiException.Kind.RETRYABLE);
        assertThat(kind(503, null)).isEqualTo(SpiException.Kind.RETRYABLE);
        assertThat(kind(400, "Throttling.User")).isEqualTo(SpiException.Kind.RATE_LIMITED);
    }

    @Test
    void healthNeedsKeysAndSignName() {
        assertThat(provider.health(TckCallContexts.of(Map.of("accessKeyId", "a", "accessKeySecret", "b"), settings()))
                        .state()
                        .name())
                .isEqualTo("UP");
        assertThat(provider.health(TckCallContexts.of(Map.of("accessKeyId", "a"), settings()))
                        .state()
                        .name())
                .isEqualTo("DOWN");
        assertThat(stub.requests()).isEmpty();
    }

    private static SpiException.Kind kind(int status, String code) {
        SpiException e = catchThrowableOfType(SpiException.class, () -> AliyunSmsProvider.classify(status, code));
        assertThat(e).isNotNull();
        return e.kind();
    }
}
