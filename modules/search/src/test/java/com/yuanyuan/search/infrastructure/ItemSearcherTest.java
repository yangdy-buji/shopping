package com.yuanyuan.search.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ItemSearcherTest {

    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void didYouMeanReplacesMisspelledWords() {
        assertThat(
                        ItemSearcher.didYouMean(
                                json.readTree(
                                        "[{\"text\":\"red\",\"options\":[]},{\"text\":\"skilet\",\"options\":[{\"text\":\"skillet\"}]}]")))
                .isEqualTo("red skillet");
        assertThat(ItemSearcher.didYouMean(json.readTree("[{\"text\":\"red\",\"options\":[]}]")))
                .isNull();
        assertThat(ItemSearcher.didYouMean(json.readTree("[]"))).isNull();
        assertThat(ItemSearcher.didYouMean(json.missingNode())).isNull();
    }

    @Test
    void mappingIsBundled() {
        assertThat(ItemIndexStore.mappingJson()).contains("\"family_id\"").contains("scaled_float");
    }
}
