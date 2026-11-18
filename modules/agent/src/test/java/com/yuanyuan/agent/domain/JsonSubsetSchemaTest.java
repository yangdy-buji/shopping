package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class JsonSubsetSchemaTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String SCHEMA = """
            {"type":"object","properties":{"label":{"type":"string","enum":["refund","where_is_my_order"]},
             "score":{"type":"integer"},"tags":{"type":"array","items":{"type":"string"}}},
             "required":["label","score"],"additionalProperties":false}""";

    static java.util.List<String> errors(String value) {
        return JsonSubsetSchema.validate(JSON.readTree(SCHEMA), JSON.readTree(value));
    }

    @Test
    void validObjectPasses() {
        assertThat(errors("{\"label\":\"refund\",\"score\":3,\"tags\":[\"a\"]}"))
                .isEmpty();
        assertThat(errors("{\"label\":\"refund\",\"score\":3.0}")).isEmpty();
    }

    @Test
    void violationsAreReportedByPathWithoutValues() {
        assertThat(errors("{\"label\":\"refund\"}")).containsExactly("$.score: required");
        assertThat(errors("{\"label\":\"other\",\"score\":1}")).containsExactly("$.label: enum");
        assertThat(errors("{\"label\":\"refund\",\"score\":\"1\"}")).containsExactly("$.score: type");
        assertThat(errors("{\"label\":\"refund\",\"score\":1.5}")).containsExactly("$.score: type");
        assertThat(errors("{\"label\":\"refund\",\"score\":1,\"extra\":true}"))
                .containsExactly("$.extra: additionalProperties");
        assertThat(errors("{\"label\":\"refund\",\"score\":1,\"tags\":[1]}")).containsExactly("$.tags[0]: type");
        assertThat(errors("[]")).containsExactly("$: type");
    }
}
