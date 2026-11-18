package com.yuanyuan.plugin.logisticseasypost;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.logistics.AddressCheck;
import com.yuanyuan.spi.logistics.AddressVerification;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** EasyPost 地址校验响应的解析。平台 SPI 计划 M3：由平台 {@code AddressVerifierTest} 的 EasyPost 部分搬来，样本与断言不变（建议地址改为契约的 {@link Address}）。 */
class EasyPostAddressVerificationTest {

    static final AddressCheck INPUT = new AddressCheck(
            "Ann",
            "+14155550101",
            new Address("417 montgomery street", "floor 5", "san francisco", "ca", "94104", "US"));

    /** 录制自 EasyPost 文档示例的响应结构（POST /v2/addresses，verify = delivery）。 */
    @Test
    void parsesEasyPostSuccess() {
        String body = """
                {"id":"adr_1","street1":"417 MONTGOMERY ST FL 5","street2":"","city":"SAN FRANCISCO","state":"CA","zip":"94104-1129","country":"US","residential":false,
                 "verifications":{"delivery":{"success":true,"errors":[],"details":{"latitude":37.79,"longitude":-122.40}}}}
                """;
        AddressVerification v =
                EasyPostCodec.verification(INPUT, JsonMapper.builder().build().readTree(body));
        assertThat(v.deliverable()).isTrue();
        assertThat(v.suggested().line1()).isEqualTo("417 MONTGOMERY ST FL 5");
        assertThat(v.suggested().line2()).isNull();
        assertThat(v.suggested().postalCode()).isEqualTo("94104-1129");
        assertThat(v.residential()).isFalse();
        assertThat(v.poBox()).isFalse();
    }

    @Test
    void parsesEasyPostFailureMessages() {
        String body = """
                {"id":"adr_2","street1":"UNDELIVERABLE ST","city":"SAN FRANCISCO","state":"CA","zip":"94104","country":"US","residential":null,
                 "verifications":{"delivery":{"success":false,"errors":[{"code":"E.ADDRESS.NOT_FOUND","field":"address","message":"Address not found"}]}}}
                """;
        AddressVerification v =
                EasyPostCodec.verification(INPUT, JsonMapper.builder().build().readTree(body));
        assertThat(v.deliverable()).isFalse();
        assertThat(v.suggested()).isNull();
        assertThat(v.messages()).containsExactly("Address not found");
        assertThat(v.residential()).isNull();
    }

    @Test
    void classifiesPoBoxAndMilitary() {
        AddressVerification poBox = EasyPostCodec.verification(
                new AddressCheck("A", "1", new Address("P.O. Box 123", null, "Austin", "TX", "73301", "US")),
                JsonMapper.builder().build().readTree("{\"verifications\":{\"delivery\":{\"success\":false}}}"));
        assertThat(poBox.poBox()).isTrue();
        AddressVerification military = EasyPostCodec.verification(
                new AddressCheck("A", "1", new Address("Unit 2050 Box 4190", null, "APO", "AP", "96278", "US")),
                JsonMapper.builder().build().readTree("{\"verifications\":{\"delivery\":{\"success\":false}}}"));
        assertThat(military.military()).isTrue();
    }
}
