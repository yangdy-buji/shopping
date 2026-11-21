package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 读工具出口脱敏（平台 SPI 计划 N3 步骤 3，设计变更 platform-spi #553）。 */
class ToolOutputRedactorTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static final String NAME = "Jane Doe";
    static final String EMAIL = "jane.doe@example.com";
    static final String PHONE = "(415) 555-0123";
    static final String STREET = "742 Evergreen Terrace";
    static final String ZIP = "94105";
    static final String CARD = "4242 4242 4242 4242";

    static JsonNode tree(String json) {
        return JSON.readTree(json);
    }

    @Test
    void personalFieldsAreRemovedByName() {
        JsonNode t = tree("{\"orderNo\":\"O1\",\"name\":\"" + NAME + "\",\"firstName\":\"Jane\",\"lastName\":\"Doe\","
                + "\"email\":\"" + EMAIL + "\",\"phone\":\"" + PHONE + "\",\"line1\":\"" + STREET
                + "\",\"line2\":\"Apt 2\","
                + "\"address\":{\"city\":\"Springfield\"},\"street\":\"Main\",\"zip\":\"" + ZIP
                + "\",\"state\":\"CA\"}");

        ToolOutputRedactor.Result r = ToolOutputRedactor.redact(t);

        String out = JSON.writeValueAsString(t);
        assertThat(out)
                .doesNotContain(NAME)
                .doesNotContain("Jane")
                .doesNotContain("Doe")
                .doesNotContain(EMAIL)
                .doesNotContain("555-0123")
                .doesNotContain(STREET)
                .doesNotContain("Springfield")
                .doesNotContain(ZIP)
                .contains("\"orderNo\":\"O1\"")
                .contains("\"state\":\"CA\"");
        assertThat(r.removed()).isEqualTo(10);
    }

    @Test
    void freeTextIsMaskedInNestedObjectsAndLists() {
        JsonNode t = tree("{\"timeline\":[{\"content\":\"Call me at " + PHONE + " or mail " + EMAIL + "\"},"
                + "{\"content\":\"Ship to " + STREET + " please\"}],"
                + "\"notes\":[\"card " + CARD + "\",\"PO Box 123\"],"
                + "\"deep\":{\"more\":{\"customerName\":\"" + NAME + "\",\"text\":\"ok\"}}}");

        ToolOutputRedactor.Result r = ToolOutputRedactor.redact(t);

        String out = JSON.writeValueAsString(t);
        assertThat(out)
                .doesNotContain("555-0123")
                .doesNotContain(EMAIL)
                .doesNotContain(STREET)
                .doesNotContain("4242 4242 4242 4242")
                .doesNotContain("PO Box 123")
                .doesNotContain(NAME)
                .contains("\"text\":\"ok\"");
        assertThat(r.removed()).isEqualTo(1);
        assertThat(r.masked()).isEqualTo(4);
    }

    @Test
    void businessFieldsAndInternalNumbersAreKept() {
        String json =
                "{\"productId\":1234567890123456789,\"offerId\":\"1234567890123456789\",\"orderNo\":\"4155550123\","
                        + "\"trackingNo\":\"4242424242424242\",\"brandName\":\"Acme\",\"categoryName\":\"Toys\","
                        + "\"warehouseCode\":\"LAX-1\",\"shipToZip3\":\"941\",\"zip\":\"941\",\"title\":\"Red ball\","
                        + "\"payAmount\":{\"value\":\"25.98\",\"currency\":\"USD\"},\"createdAt\":\"2026-11-20T10:00:00Z\"}";
        JsonNode t = tree(json);

        ToolOutputRedactor.Result r = ToolOutputRedactor.redact(t);

        assertThat(r.total()).isZero();
        assertThat(t).isEqualTo(tree(json));
    }

    @Test
    void knownValuesAreReplacedInFreeText() {
        JsonNode t = tree("{\"content\":\"Hi, this is Jane Doe from Springfield, my order is late\"}");

        ToolOutputRedactor.redact(t, List.of(NAME, "Jane", "Doe", "Springfield", "", "ab"));

        assertThat(t.get("content").asString())
                .doesNotContain("Jane")
                .doesNotContain("Doe")
                .doesNotContain("Springfield")
                .contains("my order is late");
    }
}
