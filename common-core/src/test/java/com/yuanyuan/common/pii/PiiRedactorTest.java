package com.yuanyuan.common.pii;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PiiRedactorTest {

    record Address(
            @Pii(PiiType.NAME) String receiver,
            @Pii(PiiType.ADDRESS) String line1,
            String state) {}

    record Customer(long id, @Pii(PiiType.EMAIL) String email, String note, Address address) {}

    @Test
    void masksAnnotatedComponentsAndScrubsOthers() {
        Customer c = new Customer(
                42, "jane@example.com", "reach me at 415-555-0123", new Address("Jane Doe", "1 Main St", "CA"));
        String s = PiiRedactor.toLogString(c);
        assertThat(s)
                .contains("id=42", "email=j***@example.com", "receiver=J*** D***", "line1=***", "state=CA")
                .doesNotContain("jane@example.com", "Jane Doe", "1 Main St", "555-0123");
    }

    record Order(long id, java.util.List<Address> addresses, java.util.Map<String, Address> byLabel) {}

    /** 回归：集合与 Map 里的 record 也按 @Pii 掩码，不能直接 toString 带出姓名与地址。 */
    @Test
    void masksRecordsInsideCollections() {
        Address a = new Address("Jane Doe", "1 Main St", "CA");
        String s = PiiRedactor.toLogString(new Order(7, java.util.List.of(a), java.util.Map.of("home", a)));
        assertThat(s)
                .contains("receiver=J*** D***", "line1=***", "home=Address[")
                .doesNotContain("Jane Doe", "1 Main St");
    }
}
