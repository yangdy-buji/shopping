package com.yuanyuan.channel.logistics.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.logistics.api.AddressVerifier.AddressInput;
import com.yuanyuan.channel.logistics.api.AddressVerifier.Verification;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AddressVerifierTest {

    static final AddressInput INPUT = new AddressInput(
            "Ann", "+14155550101", "417 montgomery street", "floor 5", "san francisco", "ca", "94104", "US");

    /** 录制自 EasyPost 文档示例的响应结构（POST /v2/addresses，verify = delivery）。 */
    @Test
    void parsesEasyPostSuccess() {
        String body = """
                {"id":"adr_1","street1":"417 MONTGOMERY ST FL 5","street2":"","city":"SAN FRANCISCO","state":"CA","zip":"94104-1129","country":"US","residential":false,
                 "verifications":{"delivery":{"success":true,"errors":[],"details":{"latitude":37.79,"longitude":-122.40}}}}
                """;
        Verification v = EasyPostAddressVerifier.parse(
                INPUT, JsonMapper.builder().build().readTree(body));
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
        Verification v = EasyPostAddressVerifier.parse(
                INPUT, JsonMapper.builder().build().readTree(body));
        assertThat(v.deliverable()).isFalse();
        assertThat(v.suggested()).isNull();
        assertThat(v.messages()).containsExactly("Address not found");
        assertThat(v.residential()).isNull();
    }

    @Test
    void stubNormalizesAndClassifies() {
        Verification ok = new StubAddressVerifier().verify(INPUT);
        assertThat(ok.deliverable()).isTrue();
        assertThat(ok.suggested().line1()).isEqualTo("417 MONTGOMERY ST");
        assertThat(ok.suggested().region()).isEqualTo("CA");

        Verification poBox = new StubAddressVerifier()
                .verify(new AddressInput("A", "1", "P.O. Box 123", null, "Austin", "TX", "73301", "US"));
        assertThat(poBox.poBox()).isTrue();
        Verification military = new StubAddressVerifier()
                .verify(new AddressInput("A", "1", "Unit 2050 Box 4190", null, "APO", "AP", "96278", "US"));
        assertThat(military.military()).isTrue();
        Verification bad = new StubAddressVerifier()
                .verify(new AddressInput("A", "1", "1 Main St", null, "X", "CA", "00000", "US"));
        assertThat(bad.deliverable()).isFalse();
        assertThat(bad.messages()).isNotEmpty();
    }
}
