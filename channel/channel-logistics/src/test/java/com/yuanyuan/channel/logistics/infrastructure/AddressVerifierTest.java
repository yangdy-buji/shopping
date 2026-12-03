package com.yuanyuan.channel.logistics.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.logistics.api.AddressVerifier.AddressInput;
import com.yuanyuan.channel.logistics.api.AddressVerifier.Verification;
import org.junit.jupiter.api.Test;

/** 地址校验的平台默认实现（本地桩）。平台 SPI 计划 M3：EasyPost 响应的解析随实现搬进接入包（{@code EasyPostAddressVerificationTest}），断言不变。 */
class AddressVerifierTest {

    static final AddressInput INPUT = new AddressInput(
            "Ann", "+14155550101", "417 montgomery street", "floor 5", "san francisco", "ca", "94104", "US");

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

    /** 中国地址（cn-#34）不套 USPS 规则：原样返回可投递、不改写，非 PO Box、非军邮。 */
    @Test
    void stubPassesChineseAddressesThrough() {
        AddressInput cn = new AddressInput("张三", "13900000000", "文三路 90 号", null, "杭州市", "浙江省", "310000", "CN");
        Verification v = new StubAddressVerifier().verify(cn);
        assertThat(v.deliverable()).isTrue();
        assertThat(v.suggested()).isEqualTo(cn);
        assertThat(v.poBox()).isFalse();
        assertThat(v.military()).isFalse();
        assertThat(v.messages()).isEmpty();
    }
}
