package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class GoodsNamesTest {

    @Test
    void usesTheTitleOfTheOnlyProduct() {
        assertThat(GoodsNames.of(List.of(" 陶瓷\n马克杯 "))).isEqualTo("陶瓷 马克杯");
        assertThat(GoodsNames.of(List.of("马克杯", "马克杯"))).isEqualTo("马克杯");
    }

    @Test
    void cutsLongTitlesByCharacter() {
        assertThat(GoodsNames.of(List.of("一二三四五六七八九十一二三四五六七八九😀多余"))).isEqualTo("一二三四五六七八九十一二三四五六七八九😀");
    }

    @Test
    void countsDifferentProducts() {
        assertThat(GoodsNames.of(List.of("马克杯", "杯垫", "马克杯"))).isEqualTo("马克杯等2种");
    }

    @Test
    void isNullWithoutTitles() {
        assertThat(GoodsNames.of(Arrays.asList(null, " "))).isNull();
        assertThat(GoodsNames.of(List.of())).isNull();
    }
}
